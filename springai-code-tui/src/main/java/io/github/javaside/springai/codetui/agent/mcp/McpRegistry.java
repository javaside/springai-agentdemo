package io.github.javaside.springai.codetui.agent.mcp;

import io.github.javaside.springai.codetui.agent.AgentTools;
import io.github.javaside.springai.codetui.agent.seam.AgentListener;
import io.github.javaside.springai.codetui.agent.media.MediaArtifactStore;
import io.github.javaside.springai.codetui.agent.media.MediaExternalizingCallback;
import io.github.javaside.springai.codetui.agent.media.TextReferenceMediaHandler;
import io.github.javaside.springai.codetui.agent.media.ToolResultMediaHandler;
import io.github.javaside.springai.codetui.agent.permission.PermissionEngine;
import io.github.javaside.springai.codetui.agent.tools.PermissionCallback;
import io.github.javaside.springai.codetui.agent.tools.ToolEventCallback;
import io.github.javaside.springai.codetui.ui.update.UiChangeListener;
import io.github.javaside.springai.codetui.ui.update.UiChangeSource;
import io.github.javaside.springai.codetui.ui.update.UiDirty;
import io.modelcontextprotocol.client.McpSyncClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.ToolCallback;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 运行期 MCP 中枢：持有<b>全量</b>条目（含 enabled:false 的），支持 /mcp 的启用/禁用即时生效 + 回写。
 * 取代裸 {@link McpClientManager} 流水线（其连接/发现/关闭静态件在此复用，不重写）。
 *
 * <p><b>装饰职责</b>：enable/初连时即用 PermissionCallback + ToolEventCallback + MediaExternalizingCallback
 * 装饰，{@link #activeTools()} 返回的始终是已装饰实例——与内置工具行为一致
 * （权限拦截 + TUI 工具活动行 + 媒体外置路径①）。
 *
 * <p><b>并发</b>：条目表用 synchronized(this) 保护；enable/disable 全程互斥于独立的 {@code toggleLock}
 * （registry 自证串行，不依赖 UI 层闸门），杜绝「enable 锁外连接在飞时 disable 插入、迟到写回把禁用复活」。
 * 连接（秒级阻塞）仍在 this 锁外做，不挡 servers()/activeTools() 读；disable 最坏被在飞 enable 挡秒级。
 * activeTools() 每回合取一次快照，回合中途切换不影响在飞回合。
 *
 * <p><b>降级契约</b>：连接失败记入 error 态（enabled 意图仍回写）；回写失败内存态照常生效、
 * ToggleResult.persisted=false 供 UI 提示；一律不抛异常。
 *
 * <p><b>变化通知纪律（事件驱动 UI，Task 4）</b>：本类同时是 {@link UiChangeSource}——
 * <ul>
 *   <li>connecting 进入（{@link #connectEnabledInParallel} 起跑）与退出
 *       （{@link #publishStartupResult}，<b>无论结果被写回还是被 close/禁用丢弃</b>）→ VIEW；</li>
 *   <li>运行期 enable / disable 的真实结果（失败也算——面板要从「禁用」翻到「失败」）→ VIEW；
 *       未知 server 不通知；</li>
 *   <li>通知在 synchronized(this) 与 {@code toggleLock} <b>都外</b>（UI 醒来要回读
 *       {@link #servers()} 这个 synchronized 快照；toggleLock 被占会反过来卡住下一次切换）；</li>
 *   <li>{@link AgentListener#onMcpReady} 的原有调用<b>保留不动</b>——信息行（scrollback）走它，
 *       与 UI wake 是两条路；</li>
 *   <li>listener 抛出的 {@link RuntimeException} 被隔离成日志，不得打断连接收尾。</li>
 * </ul>
 */
public final class McpRegistry implements UiChangeSource {

    private static final Logger log = LoggerFactory.getLogger(McpRegistry.class);

    public enum Status { CONNECTED, FAILED, DISABLED, CONNECTING }

    /** /mcp 面板一行的数据。
     *
     * @param name      server 逻辑名
     * @param source    配置来源层（用户级 / 项目级）
     * @param status    当前状态；判定顺序见 {@code servers()}
     * @param toolCount 该 server 发现的工具数
     * @param toolNames 去掉 {@code mcp__<server>__} 前缀的短名
     * @param error     失败原因；正常时为 null
     */
    public record ServerView(String name, McpConfigLoader.ConfigSource source, Status status,
                             int toolCount, List<String> toolNames, String error) { }

    /** 切换结果。
     *
     * @param applied   内存态是否达成（enable = 已连接；disable = 恒 true）
     * @param persisted 回写 mcp.json 是否成功
     * @param error     失败原因；成功时为 null
     */
    public record ToggleResult(boolean applied, boolean persisted, String error) { }

    /** reload 结果四计数（UI 打一行摘要：新增 X · 移除 Y · 重连 Z）。
     *
     * @param added     文件新增的条目数（enabled 与否都算）
     * @param removed   文件已删、被移出表的条目数
     * @param replaced  同名但配置（含 enabled 意图）变化、被替换重连的条目数
     * @param unchanged 配置未变、原样保留（连接不闪断）的条目数
     */
    public record ReloadResult(int added, int removed, int replaced, int unchanged) { }

    private static final class Entry {
        final McpConfigLoader.LoadedServer loaded;
        boolean enabled;
        McpSyncClient client;                       // null = 未连接
        List<ToolCallback> tools = List.of();       // 已装饰
        String error;                               // 最近一次连接失败摘要
        boolean connectedForTest;                   // 测试钩子：无真实 client 也视作已连接（生产恒 false）
        boolean connecting;                         // 启动期后台连接在飞（决定 /mcp 面板显示「连接中」而非「失败」）

        Entry(McpConfigLoader.LoadedServer loaded) {
            this.loaded = loaded;
            this.enabled = loaded.config().enabled();
        }
    }

    private final Map<String, Entry> entries = new LinkedHashMap<>();
    /** enable/disable 全程互斥锁（连接阻塞期间不占 this，读方法不受挡）。锁序：toggleLock 外、this 内。 */
    private final Object toggleLock = new Object();
    private final Path root;
    private final AgentListener listener;
    private final MediaArtifactStore mediaStore;
    private final ToolResultMediaHandler mediaHandler;
    private final PermissionEngine permissionEngine;
    private volatile io.github.javaside.springai.codetui.agent.hooks.HookRegistry searchHooks;

    public void bindSearchHooks(io.github.javaside.springai.codetui.agent.hooks.HookRegistry hooks) {
        this.searchHooks = hooks;
    }

    /**
     * 已 {@link #close()}。启动期后台连接是<b>唯一</b>能在 close 之后仍拿到一个活 client 的路径——
     * 那个 client 若照常写回 entry，就成了没人认领的孤儿子进程（{@code mcp_smoke.py} 有一条断言盯它）。
     * 故写回时在锁内查这个位，为真就当场关掉刚连上的 client、不写回。
     */
    private volatile boolean closed;

    /** 启动/reload 后台连接池；{@link #close()} 要 shutdownNow 它们，否则退出要等最慢的 server。
     * 是列表：reload 与启动期连接重叠时各有各的池，close 一并掐。 */
    private final java.util.List<ExecutorService> connectPools =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    /** 启动期还在连的条目数（供状态栏「⟳ MCP 连接中 N」）。归零时回调一次 onMcpReady。 */
    private final java.util.concurrent.atomic.AtomicInteger connecting =
            new java.util.concurrent.atomic.AtomicInteger();

    // ── 变化通知（事件驱动 UI；见类注释「变化通知纪律」） ──────────────────
    private volatile UiChangeListener uiChangeListener = UiChangeListener.noop();

    /** 单调递增的状态版本。仅诊断用，不参与任何跨 source 比较。 */
    private final AtomicLong uiVersion = new AtomicLong();

    private long changed() {
        return uiVersion.incrementAndGet();
    }

    /**
     * 发布一次 VIEW 变化。调用点必须已在 synchronized(this) 与 toggleLock <b>都外</b>；
     * listener 异常只记日志——调用方是 mcp-connect / mcp-disable-close / UI 后台线程，
     * 异常回传会把连接收尾（计数递减、孤儿关闭）炸掉。
     */
    private void publish(long version) {
        if (version <= 0) return;
        try {
            uiChangeListener.onUiChanged(UiDirty.VIEW);
        } catch (RuntimeException e) {
            log.warn("UI change listener failed at mcp-registry version {}", version, e);
        }
    }

    @Override
    public void setUiChangeListener(UiChangeListener listener) {
        uiChangeListener = listener == null ? UiChangeListener.noop() : listener;
    }

    @Override
    public long uiVersion() {
        return uiVersion.get();
    }

    private McpDiscoveryAdvisor discovery;

    /** 装配时选择；未显式启用时不创建索引。 */
    public void configureDiscovery(String strategy) {
        if (strategy == null || strategy.isBlank() || "legacy".equalsIgnoreCase(strategy.strip())) return;
        if (!"lucene".equalsIgnoreCase(strategy.strip())) {
            throw new IllegalArgumentException("CODETUI_TOOL_SEARCH_STRATEGY 仅支持 legacy 或 lucene");
        }
        discovery = McpDiscoveryAdvisor.create();
    }

    public McpDiscoveryAdvisor discovery() { return discovery; }

    public org.springframework.ai.tool.definition.ToolDefinition searchDefinition() {
        return discovery == null ? ToolSearch.definition() : discovery.definition();
    }

    private McpRegistry(Path root, AgentListener listener, PermissionEngine permissionEngine) {
        this.root = root;
        this.listener = listener;
        this.mediaStore = new MediaArtifactStore(root.resolve(".codetui").resolve("artifacts"), root);
        this.mediaHandler = new TextReferenceMediaHandler();
        this.permissionEngine = Objects.requireNonNull(permissionEngine,
                "permissionEngine 不可为 null：漏传等于 MCP 工具全线无权限层");
    }

    /**
     * 生产入口：全量加载两层配置 + 并行连接 enabled 项（失败进 error 态，不抛）。
     *
     * @param permissionEngine 权限引擎，须与 {@code AgentTools.build} 用的是<b>同一个实例</b>。
     *                         故它由 {@code CodeTuiApplication} 在调用本方法<b>之前</b>建好——
     *                         MCP 工具在这里就要被装饰，等不到 build。
     */
    public static McpRegistry init(Path root, AgentListener listener, PermissionEngine permissionEngine) {
        var reg = new McpRegistry(root, listener, permissionEngine);
        reg.configureDiscovery(System.getenv("CODETUI_TOOL_SEARCH_STRATEGY"));
        for (var loaded : McpConfigLoader.loadAll(root)) {
            reg.entries.put(loaded.config().name(), new Entry(loaded));
        }
        reg.connectEnabledInParallel();
        return reg;
    }

    static McpRegistry init(Path root, AgentListener listener, List<McpConfigLoader.LoadedServer> loaded,
                            PermissionEngine permissionEngine) {
        McpRegistry reg = new McpRegistry(root, listener, permissionEngine);
        for (McpConfigLoader.LoadedServer l : loaded) {
            reg.entries.put(l.config().name(), new Entry(l));
        }
        reg.connectEnabledInParallel();
        return reg;
    }

    /** 测试入口：不做启动期连接（条目按 enabled=false 或经 addConnectedForTest 塞假工具驱动）。
     *
     * <p><b>内部类型</b>：升 public 仅为跨包装配，勿在 agent 包外依赖。
     */
    public static McpRegistry initForTest(Path root, AgentListener listener,
                                   List<McpConfigLoader.LoadedServer> loaded,
                                   PermissionEngine permissionEngine) {
        McpRegistry reg = new McpRegistry(root, listener, permissionEngine);
        for (McpConfigLoader.LoadedServer l : loaded) {
            reg.entries.put(l.config().name(), new Entry(l));
        }
        return reg;
    }

    /** 测试入口（向后兼容）：自建一个隔离的默认引擎，见 {@link AgentTools#testEngine}。
     *
     * <p><b>内部类型</b>：升 public 仅为跨包装配，勿在 agent 包外依赖。
     */
    public static McpRegistry initForTest(Path root, AgentListener listener,
                                   List<McpConfigLoader.LoadedServer> loaded) {
        return initForTest(root, listener, loaded, AgentTools.testEngine(root));
    }

    /** 测试钩子：把条目直接置为「已启用、已连接、给定工具」（client 仍 null，close 时自然跳过）。
     *
     * <p><b>内部类型</b>：升 public 仅为跨包装配，勿在 agent 包外依赖。
     */
    public synchronized void addConnectedForTest(String name, List<ToolCallback> decoratedTools) {
        Entry e = Objects.requireNonNull(entries.get(name), name);
        e.enabled = true;
        e.error = null;
        e.tools = List.copyOf(decoratedTools);
        e.connectedForTest = true;
    }

    /**
     * 启动期并行连接，<b>不等它连完</b>——{@code init} 立即返回，TUI 立刻渲染。
     *
     * <p><b>为什么可以不等</b>：{@code CodingAgent.submit} 每回合都重新快照 {@link #activeTools()}，
     * 工具晚到几秒只影响这几秒内发出的回合，不影响之后任何一回合。而等它连完的代价是实测的：
     * 一个远程 HTTP server（context7）就要 5~8 秒，那几秒里屏幕是空的。
     *
     * <p><b>此处再也不能说「无并发访问，不加锁」了</b>——原来的写法靠 join 保证写回发生在
     * 任何读之前，现在写回与 {@code servers()}/{@code activeTools()} 真并发。写回走
     * {@link #publishStartupResult}，在 this 锁内做；连接本身留在锁外（秒级，锁住会挡死读）。
     */
    private void connectEnabledInParallel() {
        connectInBackground(entries.values().stream().filter(e -> e.enabled).toList());
    }

    /**
     * 对给定条目集合起后台并行连接，<b>不等连完</b>——启动与 reload 共用。
     *
     * <p><b>为什么可以不等</b>：{@code CodingAgent.submit} 每回合都重新快照 {@link #activeTools()}，
     * 工具晚到几秒只影响这几秒内发出的回合，不影响之后任何一回合。而等它连完的代价是实测的：
     * 一个远程 HTTP server（context7）就要 5~8 秒，那几秒里屏幕是空的。
     *
     * <p><b>此处再也不能说「无并发访问，不加锁」了</b>——原来的写法靠 join 保证写回发生在
     * 任何读之前，现在写回与 {@code servers()}/{@code activeTools()} 真并发。写回走
     * {@link #publishStartupResult}，在 this 锁内做；连接本身留在锁外（秒级，锁住会挡死读）。
     */
    private void connectInBackground(Collection<Entry> toConnect) {
        if (toConnect.isEmpty()) {
            return;
        }
        for (Entry e : toConnect) {
            e.connecting = true;
        }
        connecting.addAndGet(toConnect.size());
        // connecting 进入的通知在状态置位<b>之后</b>（此处本来就在 this 锁外——调用方保证表已更新完）：
        // listener 醒来回读的就是「已经是 CONNECTING」的面板快照，而不是先被唤醒再看到状态翻转。
        // 顺序反过来的话，Task 7 的接线会复刻出「先唤醒、后改状态」的一帧闪烁，这里把它钉死。
        publish(changed());
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(toConnect.size(), 8), r -> {
            Thread t = new Thread(r, "mcp-connect");
            t.setDaemon(true);
            return t;
        });
        connectPools.add(pool);
        for (Entry e : toConnect) {
            CompletableFuture.runAsync(() -> connectAndDiscover(e), pool);   // 刻意不 join
        }
        pool.shutdown();   // 不再接新任务；已提交的照跑（close 时才 shutdownNow）
    }

    /** 启动期还在连的 server 数（状态栏用）。全连完/未配置 MCP 时为 0。 */
    public int connectingCount() {
        return Math.max(0, connecting.get());
    }

    /** 连接三元组：成功时 client 非 null、error 为 null；失败时反之，tools 恒空。 */
    record Connected(McpSyncClient client, List<ToolCallback> tools, String error) { }

    /**
     * 测试接缝：替换掉「真的去连一个 server」这一步。
     *
     * <p>没有它就测不了后台连接的任何一条分支——{@code McpSyncClient} 是个构造函数包私有的实体类，
     * 造不出假的；而这次改动的风险<b>全在写回时机</b>（close 竞态、in-flight 期间被 disable），
     * 不在连接本身。接缝让测试能把连接卡在半路，正好对准风险。
     */
    private volatile java.util.function.Function<McpConfigLoader.LoadedServer, Connected> connector;

    /** 测试入口：后台连接照常起，但「连接」这一步走给定的 connector。 */
    static McpRegistry initWithConnector(Path root, AgentListener listener,
                                         List<McpConfigLoader.LoadedServer> loaded,
                                         PermissionEngine permissionEngine,
                                         java.util.function.Function<McpConfigLoader.LoadedServer, Connected> connector) {
        McpRegistry reg = new McpRegistry(root, listener, permissionEngine);
        for (McpConfigLoader.LoadedServer l : loaded) {
            reg.entries.put(l.config().name(), new Entry(l));
        }
        reg.connector = connector;
        reg.connectEnabledInParallel();
        return reg;
    }

    /** 连接 + 发现 + 装饰单条目（不写回 entry——写回策略由调用方决定）。 */
    private Connected connect(Entry e) {
        java.util.function.Function<McpConfigLoader.LoadedServer, Connected> stub = connector;
        if (stub != null) {
            return stub.apply(e.loaded);
        }
        McpClientManager.ConnectOutcome out = McpClientManager.connectDetailed(e.loaded.config());
        if (out.client() == null) {
            return new Connected(null, List.of(), out.error());
        }
        List<ToolCallback> decorated = new ArrayList<>();
        for (ToolCallback raw : McpClientManager.discoverTools(out.client())) {
            decorated.add(decorate(raw));
        }
        return new Connected(out.client(), List.copyOf(decorated), null);
    }

    /** 启动期后台连接的任务体：连接在锁外，写回走 {@link #publishStartupResult}。 */
    private void connectAndDiscover(Entry e) {
        Connected c;
        try {
            c = connect(e);
        } catch (RuntimeException ex) {
            // connectDetailed 内已 guard，正常不会到这里；到了也不能让异常吞掉计数递减，
            // 否则状态栏会永远挂着「⟳ MCP 连接中 N」。
            log.warn("MCP 连接意外抛出（按失败处理）：{}", ex.toString());
            c = new Connected(null, List.of(), ex.toString());
        }
        publishStartupResult(e, c);
    }

    /**
     * 写回复查（synchronized(this) 内调用）——普适两道守卫，命中即<b>不写回</b>：
     *
     * <ul>
     *   <li><b>已 close</b>：进程要退了，这个刚连上的 client 没人会再关它——当场关掉，别写回。
     *       不查这一下就是漏孤儿子进程。</li>
     *   <li><b>Entry 已被 reload 替换/移除</b>（{@code entries.get(name) != e}）：闭包里的旧 Entry
     *       已不在表里，写回要么不可见（无害但 client 没人关），要么覆盖替换后的新条目（旧配置的
     *       工具冒充新配置的）。丢弃并当场关掉。</li>
     * </ul>
     *
     * <p>「已被 /mcp 禁用」（{@code !e.enabled}）<b>不在</b>普适两道里：它只对启动/reload 发起的
     * 连接有意义（那些连接发起时条目必然 enabled，写回时变 false 才意味着被禁用）；而 enable
     * 路径发起连接时 {@code e.enabled} 本来就还是 false（写回正是要置 true 的动作），查它等于
     * 全部误伤。enable 期间的禁用竞态由 toggleLock 串行化防住，不需要这道守卫。
     */
    private synchronized boolean writebackOrphaned(Entry e) {
        return closed || entries.get(e.loaded.config().name()) != e;
    }

    /**
     * 后台连接结果的发布点（启动期与 reload 共用）。<b>丢弃检查在锁内做</b>：普适两道
     * （{@link #writebackOrphaned}）+ 本路径专属的「已被禁用」——启动/reload 连接发起时条目
     * 必然 enabled，写回时翻 false 意味着用户在连接在飞期间从 /mcp 关掉了它，写回等于把禁用
     * 悄悄复活。
     *
     * <p>无论走哪条路，{@code connecting} 计数都要递减：状态栏和 onMcpReady 都靠它。
     */
    private void publishStartupResult(Entry e, Connected c) {
        McpSyncClient orphan = null;
        synchronized (this) {
            e.connecting = false;
            if (writebackOrphaned(e) || !e.enabled) {
                orphan = c.client();
            } else {
                e.client = c.client();
                e.tools = c.tools();
                e.error = c.error();
            }
        }
        // 通知在 this 锁外（见类注释）：无论写回还是被丢弃，面板都要从「连接中」翻页。
        publish(changed());
        if (orphan != null) {
            closeQuietly(orphan);
        }
        if (connecting.decrementAndGet() == 0 && !closed) {
            int tools;
            int servers;
            synchronized (this) {
                tools = entries.values().stream().filter(x -> x.enabled).mapToInt(x -> x.tools.size()).sum();
                servers = (int) entries.values().stream().filter(x -> x.enabled && x.client != null).count();
            }
            listener.onMcpReady(servers, tools);   // 信息行走原通道，与 UI wake 不合并
        }
    }

    /** 关一个没人认领的 client。失败只记 WARN——这条路本身就是收尾，再抛没有任何人能处理。 */
    private static void closeQuietly(McpSyncClient client) {
        try {
            client.closeGracefully();
        } catch (Exception ex) {
            log.warn("MCP client 关闭异常（忽略）：{}", ex.getMessage());
        }
    }

    /**
     * 本 registry 装饰 MCP 工具时用的权限引擎。
     *
     * <p>供 {@code AgentTools.build} 的向后兼容重载取用——让「内置工具与 MCP 工具共用同一个引擎」
     * 由类型保证，而不是靠调用方记得传对同一个对象。
     *
     * <p><b>内部类型</b>：升 public 仅为跨包装配，勿在 agent 包外依赖。
     */
    public PermissionEngine permissionEngine() {
        return permissionEngine;
    }

    /**
     * 包私供测试断言装饰链（最外层 {@link PermissionCallback}）。
     *
     * <p>运行期 {@code /mcp} 启用的 server 也走这里——故权限层<b>不能</b>改成「装配期一次性包装」，
     * 那会让启动后新启用的 server 漏掉整层。
     *
     * <p>链自外向内：{@code PermissionCallback → ResilientMcpToolCallback → ToolEventCallback →
     * 媒体外置 → 真实工具}。{@link ResilientMcpToolCallback} 必须在 {@code ToolEventCallback}
     * <b>之外</b>（失败先被记成 ok=false，TUI 保留 ✗，再被转成错误文本）、{@code PermissionCallback}
     * <b>之内</b>（权限拒绝不经它，语义不变）。
     *
     * <p><b>内部类型</b>：升 public 仅为跨包装配，勿在 agent 包外依赖。
     */
    public ToolCallback decorate(ToolCallback raw) {
        return new PermissionCallback(
                new ResilientMcpToolCallback(
                        new ToolEventCallback(
                                new MediaExternalizingCallback(raw, mediaStore, mediaHandler, root), listener)),
                permissionEngine, listener);
    }

    /** /mcp 面板数据源（快照）。 */
    public synchronized List<ServerView> servers() {
        List<ServerView> out = new ArrayList<>();
        for (Entry e : entries.values()) {
            String name = e.loaded.config().name();
            // 顺序要紧：connecting 必须排在 FAILED 之前判。启动头几秒里 client 还是 null，
            // 照老写法会一律显示成「连接失败」——那是在报一个还没发生的错。
            Status status = !e.enabled ? Status.DISABLED
                    : (e.client != null || e.connectedForTest) ? Status.CONNECTED
                    : e.connecting ? Status.CONNECTING : Status.FAILED;
            // 本 entry 的注册名前缀（与 McpClientManager.prefixedName 同款 sanitize），按已知前缀精确剥离。
            String prefix = "mcp__" + org.springframework.ai.mcp.McpToolUtils.format(name) + "__";
            List<String> shortNames = e.tools.stream()
                    .map(t -> shortName(prefix, t.getToolDefinition().name())).toList();
            out.add(new ServerView(name, e.loaded.source(), status,
                    e.tools.size(), shortNames, e.error));
        }
        return out;
    }

    public List<ToolCallback> toolsForDispatch(java.util.function.Predicate<String> allowed, boolean explicitlySelected) {
        List<ToolCallback> direct = new ArrayList<>();
        Map<String, List<ToolCallback>> deferred = new LinkedHashMap<>();
        for (var group : authorizedGroups(explicitlySelected)) {
            var filtered = group.tools().stream().filter(t -> allowed.test(t.getToolDefinition().name())).toList();
            if (filtered.isEmpty()) continue;
            if (explicitlySelected || group.exposure() == McpServerConfig.Exposure.DIRECT) direct.addAll(filtered);
            else deferred.put(group.name(), filtered);
        }
        if (!deferred.isEmpty() && allowed.test("ToolSearch")) {
            direct.add(new ToolSearch(deferred, raw -> new PermissionCallback(
                    new ToolEventCallback(raw, listener, null, searchHooks), permissionEngine, listener)));
        }
        return direct;
    }

    /** 仅提前排除无条件 deny，参数相关规则仍由原 PermissionCallback 在执行时判定。 */
    public List<ToolGroup> authorizedGroups(boolean explicitlySelected) {
        var denied = permissionEngine.effectiveRules().stream()
                .filter(r -> r.behavior() == io.github.javaside.springai.codetui.agent.permission.PermissionBehavior.DENY
                        && r.pattern() == null).toList();
        java.util.function.Predicate<String> blocked = name -> denied.stream()
                .anyMatch(rule -> rule.matches(name, "", false, root));
        List<ToolGroup> result = new ArrayList<>();
        for (var group : toolGroups()) {
            if (!explicitlySelected && group.exposure() == McpServerConfig.Exposure.DEFERRED
                    && blocked.test("ToolSearch")) continue;
            var tools = group.tools().stream().filter(t -> !blocked.test(t.getToolDefinition().name())).toList();
            if (!tools.isEmpty()) result.add(new ToolGroup(group.name(), group.exposure(), tools));
        }
        return result;
    }

    public record ToolGroup(String name, McpServerConfig.Exposure exposure, List<ToolCallback> tools) { }

    /** 锁内只复制注册信息，定义解析与授权筛选在锁外完成。 */
    public synchronized List<ToolGroup> toolGroups() {
        List<ToolGroup> groups = new ArrayList<>();
        entries.forEach((name, entry) -> {
            var mode = entry.loaded.config().exposure();
            if (entry.enabled && !entry.tools.isEmpty() && mode != McpServerConfig.Exposure.HIDDEN) {
                groups.add(new ToolGroup(name, mode, List.copyOf(entry.tools)));
            }
        });
        return List.copyOf(groups);
    }

    public Map<String, List<ToolCallback>> activeToolsByServer() {
        Map<String, List<ToolCallback>> groups = new LinkedHashMap<>();
        for (var group : toolGroups()) groups.put(group.name(), group.tools());
        return groups;
    }

    /** 当前「已启用且已连接」server 的已装饰工具（每回合快照）。 */
    public synchronized List<ToolCallback> activeTools() {
        List<ToolCallback> out = new ArrayList<>();
        for (Entry e : entries.values()) {
            if (e.enabled && e.loaded.config().exposure() == McpServerConfig.Exposure.DIRECT) {
                out.addAll(e.tools);
            }
        }
        return out;
    }

    /**
     * 启用：连接（阻塞，秒级——调用方放后台线程）+ 发现 + 装饰 + 回写 enabled:true。
     * 连接失败也回写（用户意图是启用，下次启动自动重试）；已连接则幂等返回成功。
     *
     * <p>UI 通知在 toggleLock <b>外</b>发布（见类注释）：真实结果（含失败）都是面板状态变化。
     */
    public ToggleResult enable(String name) {
        ToggleResult result;
        synchronized (toggleLock) {
            Entry e;
            synchronized (this) {
                e = entries.get(name);
                if (e == null) {
                    return new ToggleResult(false, false, "未知 server：" + name);   // 未知：不通知
                }
                if (e.enabled && (e.client != null || e.connectedForTest)) {
                    return new ToggleResult(true, true, null);                      // 幂等命中：不通知
                }
            }
            connectAndPublish(e);
            boolean persisted = McpConfigWriter.setEnabled(e.loaded.file(), name, true);
            synchronized (this) {
                result = new ToggleResult(e.client != null, persisted, e.error);
            }
        }
        publish(changed());   // toggleLock 外：真实结果（成功/失败都算）→ VIEW
        return result;
    }

    /** 运行期写回策略：连接在 this 锁外做（阻塞秒级），仅结果发布时短暂持锁（调用方持 toggleLock）。
     * 写回前过 {@link #writebackOrphaned} 普适两道——enable 在飞时条目被 reload 替换或进程
     * 退出，写回就是孤儿/僵尸，与启动期连接同一类风险（原来只挡了启动期一条路）。
     * 「被禁用」不在检查里，见 {@link #writebackOrphaned} 的说明。 */
    private void connectAndPublish(Entry e) {
        Connected c = connect(e);
        McpSyncClient orphan = null;
        synchronized (this) {
            if (writebackOrphaned(e)) {
                orphan = c.client();
            } else {
                e.enabled = true;
                e.client = c.client();
                e.tools = c.tools();
                e.error = c.error();
            }
        }
        if (orphan != null) {
            closeQuietly(orphan);
        }
    }

    /**
     * 运行期重载两层 {@code mcp.json}（/reload 与 /mcp 面板 r 键）——改配置文件不再需要重启。
     *
     * <p><b>diff 语义（按名字）</b>：新增条目入表、enabled 则后台连接；删除条目摘工具关连接移出表；
     * 同名但配置（record equals，含 enabled 意图）变化则换 Entry 重连；未变的原样保留——已连接的
     * <b>不闪断</b>。enabled 意图以文件为准（手改 {@code enabled} 也生效）。
     *
     * <p><b>与 toggle 回写失败的交互</b>：{@code /mcp} 切换回写失败时文件保留装载时的旧值，
     * diff 比较「装载时配置 vs 文件现值」相等 → 走 unchanged，运行期的启停状态保留——reload
     * 不把用户在面板里做的选择打掉。
     *
     * <p><b>并发</b>：diff 与表更新持 toggleLock（毫秒级，防与 enable/disable 交错重复关同一
     * client）；秒级连接在两把锁外后台并行（{@link #connectInBackground}），在飞旧连接的迟到
     * 写回由 {@link #writebackOrphaned} 的替换守卫丢弃。
     */
    public ReloadResult reload() {
        return reload(McpConfigLoader.loadAll(root));
    }

    /** 显式列表版（测试入口，同 {@code initForTest} 理由：不读真实两层文件，避免 user.home 污染）。 */
    public ReloadResult reload(List<McpConfigLoader.LoadedServer> fresh) {
        List<Entry> toConnect = new ArrayList<>();
        List<McpSyncClient> toClose = new ArrayList<>();
        int added = 0, removed = 0, replaced = 0, unchanged = 0;
        synchronized (toggleLock) {
            synchronized (this) {
                java.util.Set<String> freshNames = new java.util.LinkedHashSet<>();
                for (McpConfigLoader.LoadedServer l : fresh) {
                    freshNames.add(l.config().name());
                }
                // 删除：表里有、文件没有
                var it = entries.values().iterator();
                while (it.hasNext()) {
                    Entry e = it.next();
                    if (!freshNames.contains(e.loaded.config().name())) {
                        if (e.client != null) {
                            toClose.add(e.client);
                        }
                        it.remove();
                        removed++;
                    }
                }
                // 新增 / 替换 / 未变（按文件的插入序重排，面板顺序跟文件走）
                Map<String, Entry> reordered = new LinkedHashMap<>();
                for (McpConfigLoader.LoadedServer l : fresh) {
                    String name = l.config().name();
                    Entry old = entries.get(name);
                    if (old == null) {
                        Entry e = new Entry(l);
                        added++;
                        if (e.enabled) {
                            toConnect.add(e);
                        }
                        reordered.put(name, e);
                    } else if (!old.loaded.config().equals(l.config())) {
                        // 参数或 enabled 意图变化：换 Entry（旧连接后台关，新配置后台连）
                        if (old.client != null) {
                            toClose.add(old.client);
                        }
                        Entry e = new Entry(l);
                        replaced++;
                        if (e.enabled) {
                            toConnect.add(e);
                        }
                        reordered.put(name, e);
                    } else {
                        unchanged++;
                        reordered.put(name, old);
                    }
                }
                entries.clear();
                entries.putAll(reordered);
            }
        }
        // 收尾在两把锁外：关旧连接有界（closeAll 的 2s 预算）、新连接后台、面板刷新
        if (!toClose.isEmpty()) {
            Thread t = new Thread(() -> McpClientManager.closeAll(toClose), "mcp-reload-close");
            t.setDaemon(true);
            t.start();
        }
        connectInBackground(toConnect);
        publish(changed());
        return new ReloadResult(added, removed, replaced, unchanged);
    }

    /** 禁用：摘除工具（下回合快照即不含）+ 后台优雅关连接 + 回写 enabled:false。即时完成
     *（最坏被在飞 enable 的 toggleLock 挡秒级；UI 单飞契约成立时永不发生）。
     *
     * <p>UI 通知在 toggleLock <b>外</b>发布（见类注释）。 */
    public ToggleResult disable(String name) {
        ToggleResult result;
        synchronized (toggleLock) {
            McpSyncClient toClose;
            Entry e;
            synchronized (this) {
                e = entries.get(name);
                if (e == null) {
                    return new ToggleResult(false, false, "未知 server：" + name);   // 未知：不通知
                }
                toClose = e.client;
                e.client = null;
                e.tools = List.of();
                e.enabled = false;
                e.error = null;
                e.connectedForTest = false;
            }
            if (toClose != null) {
                Thread t = new Thread(() -> {
                    try {
                        toClose.closeGracefully();
                    } catch (Exception ex) {
                        log.warn("MCP client 关闭异常（忽略）：{}", ex.getMessage());
                    }
                }, "mcp-disable-close");
                t.setDaemon(true);
                t.start();
            }
            boolean persisted = McpConfigWriter.setEnabled(e.loaded.file(), name, false);
            result = new ToggleResult(true, persisted, null);
        }
        publish(changed());   // toggleLock 外：摘除结果 → VIEW
        return result;
    }

    /**
     * 退出清理：关所有在连 client（复用 2s 预算逻辑）。
     *
     * <p><b>{@code closed} 必须先置位、再收集</b>：置位之后，任何还在飞的启动期连接在
     * {@link #publishStartupResult} 里都会看到它，把自己刚连上的 client 就地关掉。
     * 反过来（先收集再置位）会留下一个窗口：那一瞬间连上的 client 既不在收集到的名单里、
     * 又因为 closed 还没置位而被写进了 entry——没人再关它，就是孤儿子进程。
     *
     * <p>{@code shutdownNow} 掐掉尚未开跑的连接任务，否则退出要陪最慢的那个 server 等满超时。
     */
    public void close() {
        closed = true;
        if (discovery != null) discovery.close();
        for (ExecutorService pool : connectPools) {
            pool.shutdownNow();
        }
        List<McpSyncClient> toClose;
        synchronized (this) {
            toClose = entries.values().stream()
                    .map(e -> e.client).filter(Objects::nonNull).toList();
        }
        McpClientManager.closeAll(toClose);
    }

    /** 按本 server 的已知前缀 {@code mcp__<server>__} 剥出短名（含 {@code __} 的工具名不被过度剥离）；不匹配则原样。 */
    static String shortName(String prefix, String registered) {
        return registered.startsWith(prefix) ? registered.substring(prefix.length()) : registered;
    }
}
