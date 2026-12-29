package io.github.javaside.springai.codetui;

import io.github.javaside.springai.codetui.agent.AgentTools;
import io.github.javaside.springai.codetui.agent.llm.AnthropicProvider;
import io.github.javaside.springai.codetui.agent.CodingAgent;
import io.github.javaside.springai.codetui.agent.llm.DeepSeekProvider;
import io.github.javaside.springai.codetui.agent.llm.GeminiProvider;
import io.github.javaside.springai.codetui.agent.llm.LlmProvider;
import io.github.javaside.springai.codetui.agent.llm.LlmTimeouts;
import io.github.javaside.springai.codetui.agent.llm.ModelPreference;
import io.github.javaside.springai.codetui.agent.llm.OpencodeGoProvider;
import io.github.javaside.springai.codetui.agent.llm.OpenAiProvider;
import io.github.javaside.springai.codetui.agent.llm.ProviderRegistry;
import io.github.javaside.springai.codetui.agent.llm.QwenProvider;
import io.github.javaside.springai.codetui.agent.llm.StreamIdleTimeoutProvider;
import io.github.javaside.springai.codetui.agent.llm.StreamRetryConfig;
import io.github.javaside.springai.codetui.agent.llm.UsageRecordingProvider;
import io.github.javaside.springai.codetui.agent.llm.ZhipuProvider;
import io.github.javaside.springai.codetui.agent.goal.ChatClientGoalEvaluator;
import io.github.javaside.springai.codetui.agent.goal.GoalConfig;
import io.github.javaside.springai.codetui.agent.goal.GoalEvaluationRunner;
import io.github.javaside.springai.codetui.agent.goal.GoalEvaluator;
import io.github.javaside.springai.codetui.agent.goal.GoalManager;
import io.github.javaside.springai.codetui.agent.goal.GoalStateSnapshot;
import io.github.javaside.springai.codetui.agent.mcp.McpRegistry;
import io.github.javaside.springai.codetui.agent.permission.DangerousPaths;
import io.github.javaside.springai.codetui.agent.permission.PermissionConfig;
import io.github.javaside.springai.codetui.agent.permission.PermissionConfigLoader;
import io.github.javaside.springai.codetui.agent.permission.PermissionEngine;
import io.github.javaside.springai.codetui.agent.permission.PermissionMode;
import io.github.javaside.springai.codetui.agent.seam.AgentListener;
import io.github.javaside.springai.codetui.agent.session.FileSessionRepository;
import io.github.javaside.springai.codetui.agent.session.SessionCatalog;
import io.github.javaside.springai.codetui.agent.session.SessionIds;
import io.github.javaside.springai.codetui.agent.session.TokenUsageAccumulator;
import io.github.javaside.springai.codetui.headless.HeadlessRunner;
import io.github.javaside.springai.codetui.ui.CodeTuiView;
import io.github.javaside.springai.codetui.ui.ConversationState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.bridge.SLF4JBridgeHandler;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * springai-code-tui 入口 —— 接入真实 {@link CodingAgent}，装配模型 / 工具 / TUI 并启动。
 */
public class CodeTuiApplication {

    private static final Logger log = LoggerFactory.getLogger(CodeTuiApplication.class);

    /** {@code --permission-mode} 的参数名（取值 {@code plan}/{@code default}/{@code acceptEdits}）。 */
    private static final String PERMISSION_MODE_FLAG = "--permission-mode";

    public static void main(String[] args) throws Exception {
        // -h/--help 必须是第一件事：帮助要能在「一家 key 都没配」的新机器上看到，所以它得早于
        // key 检测（更别说 MCP / TUI）。此时还没起任何线程、还没装 JUL 桥，打完直接 return，
        // JVM 自然退出——不需要 System.exit（那是给 OkHttp 残留线程准备的，这里还不存在）。
        if (hasHelpFlag(args)) {
            System.out.print(usageText());
            return;
        }
        // 渲染诊断开关（Terminal.app 崩溃诱因二分）：必须在任何 UI 类加载之前落成 property。
        applyRenderDiagFlags(args);
        // 必须早于 HTTP 客户端 / MCP / TUI 初始化：JUL 默认 ConsoleHandler 会绕过
        // 行内渲染器直写 stderr，使真实光标与差分帧失步。保留告警及异常栈，统一写入文件。
        // 先移除旧 handlers（含已有桥接）再安装，重复初始化也只会保留一个桥接。
        SLF4JBridgeHandler.removeHandlersForRootLogger();
        SLF4JBridgeHandler.install();
        Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath();

        // 会话选择（多槽）：默认每次启动 = 新 session（干净上下文、新文件，不读旧历史）；
        // -c / --continue 恢复「最近一次」会话（按文件最后修改时间选），--resume <前缀> 恢复指定会话。
        // 目录扫描无条件执行但只读文件名+mtime（瞬时）；会话内容仍惰性加载——默认启动不解析任何会话文件。
        // 这一段不依赖 ConversationState，TUI 与 headless（-p）两模式共用（spec 定案）。
        Path sessionsDir = root.resolve(".codetui").resolve("sessions");
        boolean wantContinue = hasContinueFlag(args);
        String resumeValue = resumeFlagValue(args);
        if (resumeValue != null && wantContinue) {
            System.err.println("错误：--resume 与 -c/--continue 不能同时使用（两个都是恢复，请只给一个）。");
            System.exit(1);
        }
        List<SessionCatalog.SessionSummary> catalog = SessionCatalog.scan(sessionsDir);
        String resumeTarget = null;
        if (resumeValue != null) {
            resumeTarget = resolveResumeTarget(
                    catalog.stream().map(SessionCatalog.SessionSummary::id).toList(), resumeValue);
            if (resumeTarget == null) {
                List<String> hits = catalog.stream().map(SessionCatalog.SessionSummary::id)
                        .filter(id -> id.startsWith(resumeValue)).toList();
                if (hits.isEmpty()) {
                    System.err.println("错误：没有匹配 \"" + resumeValue + "\" 的会话。最近 10 个：");
                    catalog.stream().limit(10).forEach(s -> System.err.println("  " + s.id()));
                } else {
                    System.err.println("错误：\"" + resumeValue + "\" 匹配多个会话，请补长前缀：");
                    hits.forEach(id -> System.err.println("  " + id));
                }
                System.exit(1);
            }
        }
        Optional<String> latest = FileSessionRepository.latestSessionId(sessionsDir);
        boolean resumed = resumeTarget != null || (wantContinue && latest.isPresent());
        String sessionId = resumeTarget != null ? resumeTarget
                : (resumed ? latest.get() : SessionIds.newId());

        // headless 分叉：会话选择之后（两模式共用 -c/--resume 语义）、TUI 装配之前。
        // System.exit 在此——Runner 只返回退出码（测试可直调 run 不退出）。
        if (hasPrintFlag(args)) {
            System.exit(HeadlessRunner.run(args, root, sessionId, resumed));
        }

        // TUI 路径的 UI 接缝与通告器是同一个对象：state 既是 AgentListener（build/init/agent 的
        // 接缝参），pushInfo 又把开场提示落进 scrollback；headless 侧会换成它自己的监听器 + stderr。
        ConversationState state = new ConversationState();       // implements AgentListener
        Assembled a = assemble(args, root, state, state::pushInfo, true, sessionId);
        if (a == null) {
            return;   // key 缺失：文案已由 assemble 按 TUI 通道（System.out）打印，原「打印+return」语义不变
        }

        // view 段仍全程 try/finally 关 MCP/goal 池；装配段（build/agent/wire）的同一义务已随搬家
        // 落进 assemble——init() 已可能拉起子进程，任一装配步骤抛异常也不能让它们变孤儿。
        int exitCode = 0;
        try {
            // 开场提示：恢复则把上次对话回放进 scrollback（仿 Claude Code --continue，直观重现，见 ConversationState.replayHistory）；
            // -c 但无可恢复则说明；默认启动但存在旧会话则提示可用 -c。
            // 会话事实（wantContinue/latestPresent）取自装配产物 Assembled——headless 共用装配后，
            // 这两组事实的单一真相在 Assembled 而非 main 的局部变量。
            if (resumed) {
                // 跨会话恢复 goal（spec §5.4 第 6 步）：目标会话 metadata 带非终态快照 → PAUSED(RESTORED)，终态原样；
                // 无快照 / 坏快照 → restoreFrom 返 false、goal 留 INACTIVE。restoreFrom 不抛（坏输入与仓库异常都只记日志），
                // 但 goal 可能未装配（a.agent().goal() 为 null）须判空。恢复结果交给 replayHistory 打 §3.5 提示行。
                GoalManager gm = a.agent().goal();
                GoalStateSnapshot restored = (gm != null && gm.restoreFrom(sessionId)) ? gm.snapshot() : null;
                state.replayHistory(a.runtime().sessionService().getMessages(sessionId), "已恢复上次会话", restored);
            } else if (a.wantContinue()) {
                state.pushInfo("（没有可恢复的会话，已开始新会话。）");
            } else if (a.latestPresent()) {
                state.pushInfo("（提示：存在上次会话，加 -c / --continue 启动可恢复。）");
            }

            CodeTuiView view = new CodeTuiView(state, a.agent(), root);   // root：diff 渲染时读原文件 + 相对化展示路径
            view.run();
        } catch (Throwable t) {
            t.printStackTrace();
            exitCode = 1;
        } finally {
            // 保证任何路径（含 view 段抛异常）都关闭 MCP 子进程（有界 2s），避免孤儿进程
            a.mcpRegistry().close();
            // goal 评估线程池同一纪律：任何退出路径都关池。close 幂等；池是 daemon、在飞评估照跑完
            // 不拖 JVM（见 GoalEvaluationRunner 类注释），关闭后再 submit 抛 RejectedExecutionException
            // 是 app 退出路径的正常竞态。
            a.goalRunner().close();
        }
        // /exit 后立即终止 JVM。HTTP 客户端会留下非 daemon 线程——实测 OkHttp（OpenAI/智谱/Anthropic
        // 走这条）的 "OkHttp Dispatcher" 线程 keep-alive 达 60s，若不强制退出，进程会在 /exit 后卡 ~60s 才自然
        // 消亡（用户报错后立即 /exit 恰落在这 60s 窗口内，故"报过错就卡很久"）。TUI 退出语义即"立即终止"：
        // 会话已按事件原子落盘、无待刷新状态，quit() 也已在 run() 返回前恢复终端，故 System.exit 安全。
        System.exit(exitCode);
    }

    /**
     * {@link #assemble} 的产物：调用方（TUI 的 main / headless 的 Runner）继续运行所需的句柄，
     * 外加 TUI 开场提示块要的两组会话事实（wantContinue/latestPresent）。
     * public：headless 包生产消费（非为测试放宽）。
     */
    public record Assembled(
            ProviderRegistry registry,
            TokenUsageAccumulator usage,
            McpRegistry mcpRegistry,
            GoalEvaluationRunner goalRunner,
            AgentTools.AgentRuntime runtime,
            CodingAgent agent,
            boolean wantContinue,
            boolean latestPresent) {
    }

    /**
     * main 与 headless（-p）共用的公共装配段：provider 注册表 → 上次模型恢复 → 权限引擎
     * （开场通告经 {@code notice}，TUI 落 scrollback / headless 走 stderr）→ 生命周期钩子
     * （SessionStart 同步跑，两模式共用）→ MCP → goal 三件 → runtime/agent 构造与接线
     * （wireGoal/wireTodoReminder 仅 {@code tuiMode}——headless 不接 goal/todo 提醒线；
     * wireHooks 两模式都接——Stop 钩子不挑交互形态）。key 缺失与装配失败的处置见方法体内注记。
     *
     * <p><b>绝不 System.exit</b>：真机冒烟要能在同 JVM 里直调 run()，进程内退出会杀死它；
     * 退出决定权归调用方——TUI 的 main 判 null 后 return（原「打印+return」语义不变），
     * headless 的 Runner 判 null 返回 1、由 main System.exit。</p>
     *
     * <p><b>失败路径的资源纪律</b>：McpRegistry.init 之后的装配步骤抛异常时，catch 内先关
     * MCP 与 goal 池再原样 rethrow——init 已可能拉起子进程，不能让它们变孤儿；成功路径不关
     * （资源交给调用方用：TUI 整场、headless 一回合），故是 catch-关闭-rethrow 而非 finally。</p>
     *
     * <p>public：headless 包生产消费（非为测试放宽）。</p>
     *
     * @param args      启动参数（权限开关、-c 等从中解析）
     * @param root      工作区根目录
     * @param listener  UI 接缝：TUI 传 ConversationState，headless 传它自己的监听器
     * @param notice    开场通告通道：TUI 传 {@code state::pushInfo}，headless 传 {@code System.err::println}
     * @param tuiMode   true=TUI（key 缺失走 stdout、接 goal/todo 提醒线）；false=headless（key 缺失走 stderr）
     * @param sessionId 会话 id（会话选择在两模式共用段完成，由调用方传入）
     * @return 装配产物；key 缺失时 null（文案已按 {@code tuiMode} 选通道打印）
     */
    public static Assembled assemble(String[] args, Path root, AgentListener listener,
                                      Consumer<String> notice, boolean tuiMode, String sessionId) {
        // 多家 provider：谁配了 key 谁 available。至少需一家可用（通常 DeepSeek）。
        // base-url 可选：配了 *_BASE_URL 就覆盖，否则用各家内置默认（便于走代理/私有网关）。
        // 模型清单可选：配了 *_MODELS（逗号分隔，首项为默认模型）就覆盖，否则用各家内置清单。
        TokenUsageAccumulator usageAccumulator = new TokenUsageAccumulator();   // 会话级 token 采集（主/子/摘要共享）
        ProviderRegistry registry;
        try {
            registry = createProviderRegistry(root, System.getenv(), usageAccumulator);
        } catch (IllegalStateException e) {
            // key 缺失：双模式统一「打印中文文案 + return null」，绝不 System.exit（退出决定权归调用方，
            // 见方法 javadoc）。通道按 tuiMode 分流——TUI 保持原 stdout 文案；headless 的 stdout 只有
            // 最终回复，提示类输出全走 stderr（spec 定案）。
            // 边缘差异（有意接受）：key 检测原在 main 的会话选择之前，抽出后随调用方落位到会话选择之后——
            // 无 key 且 --resume/-c 冲突的机器上报错先后翻转、无 key 机器也会先扫会话目录；两者都以退出收场，无害。
            if (tuiMode) {
                System.out.println("⚠️  未检测到任何可用大模型 key。请至少配置一个：" +
                        "DEEPSEEK_API_KEY / ZHIPU_API_KEY / DASHSCOPE_API_KEY / ANTHROPIC_API_KEY / OPENAI_API_KEY / GEMINI_API_KEY / OPENCODE_GO_API_KEY，再运行。");
            } else {
                System.err.println("⚠️  未检测到任何可用大模型 key。请至少配置一个：" +
                        "DEEPSEEK_API_KEY / ZHIPU_API_KEY / DASHSCOPE_API_KEY / ANTHROPIC_API_KEY / OPENAI_API_KEY / GEMINI_API_KEY / OPENCODE_GO_API_KEY，再运行。");
            }
            return null;
        }

        restoreLastModel(registry, root, notice);                 // 上次用的模型（<root>/.codetui/model.json）
        AtomicLong activeTurnId = new AtomicLong();               // 回合计数器，仅 CodingAgent 消费，随装配内移

        // 权限引擎：整个进程<b>只有这一个</b>，三处装配点（AgentTools 装饰循环 / buildMemoryTools /
        // McpRegistry.decorate）共用它。必须建在 McpRegistry.init <b>之前</b>——MCP 工具在 init 里
        // 就被发现并装饰，那时就得拿到引擎；「MCP 工具延迟装饰」不是替代方案（运行期 /mcp 新启用的
        // server 会漏掉整层权限）。
        // 顺序上还有两件事在这之前落定：① --dangerously-skip-permissions 在任何工具可能执行之前就已解析，
        // ② 配置加载不会抛（PermissionConfigLoader 的降级契约：文件坏了就整份跳过并 WARN），
        // 故没有「引擎还没读到配置就先放行了几次」的窗口。
        boolean skipPermissions = hasBypassFlag(args);
        PermissionConfig permissionConfig = PermissionConfigLoader.load(root);
        PermissionMode cliMode = startupMode(args);
        // 优先级：--dangerously-skip-permissions > --permission-mode > 配置文件 defaultMode。
        // 前者是显式的「我知道我在做什么」，不该被一个同时出现的 --permission-mode plan 悄悄改掉语义。
        PermissionMode startMode = skipPermissions ? PermissionMode.BYPASS
                : (cliMode != null ? cliMode : permissionConfig.defaultMode());
        PermissionEngine permissionEngine = new PermissionEngine(root, permissionConfig, startMode);
        if (skipPermissions) {
            notice.accept("⚠ 已启用 --dangerously-skip-permissions：除 deny 规则与内置危险检查外，"
                    + "全部工具调用不再询问。");
            if (cliMode != null) {
                notice.accept("• 已忽略 --permission-mode " + cliMode.label()
                        + "：--dangerously-skip-permissions 优先级更高。");
            }
        } else if (startMode == PermissionMode.PLAN) {
            notice.accept("⏸ 已进入计划模式：只能读取和探索，产出计划后经你批准才会动手。");
        }
        String rootNotice = overBroadRootNotice(root);
        if (!rootNotice.isEmpty()) {
            notice.accept(rootNotice);
        }

        // 诊断开关可见性（Terminal.app 崩溃诱因二分）：任一开关开启时开场明示，
        // 避免「以为开了其实没开」让二分结论失真。三个开关默认全关=行为与主线一致。
        String diagToggles = diagnosticTogglesNotice();
        if (!diagToggles.isEmpty()) {
            notice.accept("⚠ 渲染诊断开关生效中：" + diagToggles + "（用于 Terminal.app 崩溃定位，勿长期开启）");
        }

        // 生命周期钩子（hooks）：两层加载 + 项目层信任判定（活单实例，信任态可运行期翻转）。
        // 建在 McpRegistry.init 之前：goal 三件之前均可，放 init 前保持「init 已可能拉起子进程」的
        // 孤儿防线边界不变——registry 不起进程，位置无资源约束。SessionStart 同步跑（阻塞可接受）；
        // 未信任通告/mtime 警告/钩子失败回执经 notice 通道，TUI 落 scrollback / headless 走 stderr 天然分流。
        io.github.javaside.springai.codetui.agent.hooks.HookRegistry hookRegistry =
                io.github.javaside.springai.codetui.agent.hooks.HookRegistry.load(root);
        if (hookRegistry.projectLayerUntrusted()) {
            notice.accept("⚠ 项目层 hooks.json 未信任，其钩子已跳过——/hooks 查看并信任");
        } else {
            String mtimeWarn = hookRegistry.projectFileMtimeNotice();
            if (!mtimeWarn.isEmpty()) notice.accept(mtimeWarn);
        }
        hookRegistry.runNotify(io.github.javaside.springai.codetui.agent.hooks.HookEvent.SESSION_START, notice);

        // MCP：启动期全量加载 .codetui/mcp.json（两层，含禁用项）→ 并行连接 enabled 项 → 发现+装饰工具。
        // 运行期 /mcp 可启停（详见 McpRegistry）。连接失败进 error 态、静默降级。
        // init 立即返回，连接在后台跑：实测一个远程 HTTP server 就要 5~8 秒，等它等的是一块空屏。
        // 「已发现 N 个工具」那行改由 registry 在全部连完时经 AgentListener.onMcpReady 回调补上
        // ——在这里同步算只会数到 0。
        McpRegistry mcpRegistry = McpRegistry.init(root, listener, permissionEngine);

        // goal 循环（spec §6/§7）：配置读 env 一次，状态机 / 评估调度器 / 评估器在此建成<b>唯一实例</b>，随后共享：
        // goalManager 经 build 第 7 参 → runtime.goalManager()（View goal 槽与 wireGoal 的 bindGoal
        // 都从这一份取）；goalRunner（评估线程池）与 goalEvaluator（裸 client 评估器）由 wireGoal 接进
        // agent。另建一个等于 UI 永远看不到真相（同 AgentRuntime.interjections 字段的先例措辞）。
        // goalRunner 建在 try 之外，失败路径 catch 里 close（与 mcpRegistry.close() 同一纪律）。
        GoalConfig goalConfig = GoalConfig.fromEnv();
        GoalManager goalManager = new GoalManager(goalConfig, usageAccumulator);
        GoalEvaluationRunner goalRunner = new GoalEvaluationRunner(goalConfig);
        GoalEvaluator goalEvaluator = ChatClientGoalEvaluator.create(registry, goalConfig);

        // 开场提示块要的两组会话事实（经 Assembled 带给调用方）：从 args/root 现算——签名里没有
        // 这两项，而 headless 调用方手里也没有 main 的局部变量。会话目录扫描只读文件名+mtime（瞬时），
        // 与 main 会话选择段里 catalog/latest 那两次扫描同类，不算新量级的开销。
        boolean wantContinue = hasContinueFlag(args);
        boolean latestPresent =
                FileSessionRepository.latestSessionId(root.resolve(".codetui").resolve("sessions")).isPresent();

        // 从此处起装配 runtime/agent 直至 return：init() 已可能拉起子进程，任一装配步骤抛异常也不能
        // 让它们变孤儿（catch 内关闭后原样 rethrow，见方法 javadoc 的资源纪律）。
        AgentTools.AgentRuntime runtime;
        CodingAgent agent;
        try {
            // 唯一一次读 CODETUI_STREAM_RETRY：同一 cfg 同时喂给 build（L1 三元）与 CodingAgent 构造
            // （L2 白名单），结构上保证两层开关永不漂移（勿在此处或 build 内再 fromEnv 一次）。
            StreamRetryConfig cfg = StreamRetryConfig.fromEnv();
            runtime = AgentTools.build(registry, root, listener, mcpRegistry, permissionEngine, cfg, goalManager,
                    hookRegistry);
            agent = new CodingAgent(registry, runtime.clients(), listener, sessionId, activeTurnId,
                    runtime.sessionService(), runtime.manualStrategy(), runtime.tokenCountEstimator(),
                    runtime.skills(), runtime.skillTool(), runtime.sessionRepository(),
                    runtime.reloadableSkill(), runtime.subagentRunner(), runtime.fileExternalizer(),
                    mcpRegistry, runtime.permissionEngine(), runtime.visionModels(),
                    runtime.backgroundRegistry(), runtime.backgroundResults(), runtime.interjections(),
                    // 子 agent 重载协调者必须传 runtime 那一份（持有生产 Task/ParallelTasks 两代理）——
                    // 漏传不报错（null 合法），但 /reload 从此不重载子 agent、subagentsSummary() 恒空。
                    usageAccumulator, runtime.systemPromptTokens(), cfg, runtime.subagentReloader());
            agent.bindBuiltinTools(runtime.builtinTools());
            // L1 两段式桥接线：装配期 build 已把 runtime.bridge() 包进主链 RetryingStreamChatModel，
            // 这里在 CodingAgent 构造完成后 bind（agent::onL1Retry 是包私有方法，跨包方法引用编译失败，
            // 故必须经 AgentTools.wireL1 在 agent 包内接线——见 wireL1 javadoc）。
            AgentTools.wireL1(runtime, agent);
            String preset = presetFlagValue(args);
            if (preset != null) agent.presets().select(preset, false);
            if (tuiMode) {
                // goal 三件套同一形状的两段式接线（bindGoal 包私有，经 wireGoal 在 agent 包内转接）：
                // agent 从此把回合错误/完成/清空通知 goal 状态机，并能倒扫会话尾供评估器取素材。
                // headless 不接——非交互回合没有 goal/todo 面板可喂。
                AgentTools.wireGoal(runtime, agent, goalRunner, goalEvaluator);
                // 任务面板过期提醒接线（镜像 wireGoal）：/clear 时 CodingAgent 经此清空装饰链共用的那份快照。
                AgentTools.wireTodoReminder(runtime, agent);
            }
            // 钩子 Stop 接线（bindHooks 包私有，经 wireHooks 在 agent 包内转接）：刻意在 if(tuiMode) 外——
            // headless 也走 assemble，Stop/SessionStart 须两模式都生效（spec 定案）。
            AgentTools.wireHooks(runtime, agent);
        } catch (Throwable t) {
            mcpRegistry.close();
            goalRunner.close();
            throw t;
        }
        return new Assembled(registry, usageAccumulator, mcpRegistry, goalRunner, runtime, agent,
                wantContinue, latestPresent);
    }

    /** 按环境变量构建全部 provider 并加载工作区思考配置。供 main 与测试共用。 */
    static ProviderRegistry createProviderRegistry(Path root, Map<String, String> env) {
        return createProviderRegistry(root, env, new TokenUsageAccumulator());
    }

    /** 同 {@link #createProviderRegistry(Path, Map)}，额外注入会话级 token 累加器，并给每家 provider 包采集装饰器。 */
    static ProviderRegistry createProviderRegistry(Path root, Map<String, String> env,
                                                   TokenUsageAccumulator usageAccumulator) {
        Duration idleTimeout = LlmTimeouts.from(env::get).readTimeout();
        return new ProviderRegistry(java.util.List.of(
                wrap(new DeepSeekProvider(env.get("DEEPSEEK_API_KEY"), env.get("DEEPSEEK_BASE_URL"), env.get("DEEPSEEK_MODELS")), usageAccumulator, idleTimeout),
                wrap(new ZhipuProvider(env.get("ZHIPU_API_KEY"), env.get("ZHIPU_BASE_URL"), env.get("ZHIPU_MODELS")), usageAccumulator, idleTimeout),
                wrap(new QwenProvider(env.get("DASHSCOPE_API_KEY"), env.get("DASHSCOPE_BASE_URL"), env.get("DASHSCOPE_MODELS")), usageAccumulator, idleTimeout),
                wrap(new AnthropicProvider(env.get("ANTHROPIC_API_KEY"), env.get("ANTHROPIC_BASE_URL"), env.get("ANTHROPIC_MODELS")), usageAccumulator, idleTimeout),
                wrap(new OpenAiProvider(env.get("OPENAI_API_KEY"), env.get("OPENAI_BASE_URL"), env.get("OPENAI_MODELS")), usageAccumulator, idleTimeout),
                // 直连 provider 排在聚合网关（opencode-go）之前：无偏好时的回退序优先落到原厂。
                wrap(new GeminiProvider(env.get("GEMINI_API_KEY"), env.get("GEMINI_BASE_URL"), env.get("GEMINI_MODELS"), env.get("GEMINI_PROXY")), usageAccumulator, idleTimeout),
                wrap(new OpencodeGoProvider(env.get("OPENCODE_GO_API_KEY"), env.get("OPENCODE_GO_BASE_URL"), env.get("OPENCODE_GO_MODELS")), usageAccumulator, idleTimeout)),
                io.github.javaside.springai.codetui.agent.thinking.ThinkingConfigStore.load(root));
    }

    /** 空闲超时包在 usage 采集内层，确保超时前看到的最后一笔 usage 仍在错误传播前提交。 */
    static LlmProvider wrap(LlmProvider provider, TokenUsageAccumulator accumulator, Duration idleTimeout) {
        return new UsageRecordingProvider(new StreamIdleTimeoutProvider(provider, idleTimeout), accumulator);
    }

    /**
     * 过宽工作区的启动提示；正常 root 返回空串。
     *
     * <p><b>必须有这一行</b>：过宽时判定会变严格（工作区豁免失效），用户会突然多出很多审批。
     * 不说明原因的话，表现出来就是「这程序今天怎么老弹窗」——<b>静默变严格与静默失效同样糟</b>。
     */
    static String overBroadRootNotice(Path root) {
        if (!DangerousPaths.isOverBroadRoot(root)) {
            return "";
        }
        return "⚠ 当前工作区过宽（" + root + "）：「工作区内」不再作为豁免依据，"
                + "涉及系统位置的操作会照常询问。建议切到一个具体的项目目录再运行。";
    }

    /**
     * 诊断开关取值：system property 优先（启动参数 {@code --force-fullredraw} 等在 main 顶部
     * 落成 property，早于任何 UI 类加载），env 兜底；1/true/yes 为开。
     * （Boolean.parseBoolean 只认 "true"，"1" 会被静默判 false——历史事故，勿再用。）
     */
    public static boolean envFlag(String name) {
        String v = System.getProperty(name);
        if (v == null || v.isBlank()) {
            v = System.getenv(name);
        }
        return v != null && (v.equalsIgnoreCase("true") || v.equals("1") || v.equalsIgnoreCase("yes"));
    }

    /**
     * 渲染诊断开关的启动参数名（与 {@code usageText()}、{@link StartupHelpTest} 三方同步）。
     * 参数到开关名的映射：{@code --force-fullredraw → CODETUI_FORCE_FULLREDRAW} 等。
     */
    static final Map<String, String> RENDER_DIAG_FLAGS = Map.of(
            "--insert-lines", "CODETUI_INSERT_LINES");

    /**
     * 把 {@code --force-fullredraw} / {@code --band-off} / {@code --preview-off} 三个启动参数
     * 落成同名 system property（值 "1"），供 InlineDisplay / CodeTuiView 的静态开关在类加载时读取。
     *
     * <p><b>必须整串精确相等</b>（与 {@link #hasBypassFlag} 同纪律）：{@code --force-redraw}
     * 这类前缀拼法不得误判。env 变量路径不受影响（property 优先、env 兜底）。
     */
    static void applyRenderDiagFlags(String[] args) {
        for (String a : args) {
            String prop = RENDER_DIAG_FLAGS.get(a);
            if (prop != null) {
                System.setProperty(prop, "1");
            }
        }
    }

    /** 收集生效中的渲染诊断开关名（见 InlineDisplay / CodeTuiView 的三个 env 开关）；空串=无。 */
    static String diagnosticTogglesNotice() {
        return envFlag("CODETUI_INSERT_LINES") ? "INSERT_LINES(旧插行模式)" : "";
    }

    /** TUI 路径的一行委托：通告器就是 {@code state::pushInfo}，行为与抽取前完全一致。 */
    static void restoreLastModel(ProviderRegistry registry, Path root, ConversationState state) {
        restoreLastModel(registry, root, state::pushInfo);
    }

    /**
     * 恢复上次用的模型（{@code <root>/.codetui/model.json}）。
     *
     * <p><b>为什么是「构造完 registry 之后 select」而不是做成构造入参</b>：
     * {@link ProviderRegistry} 不该认识磁盘，且改构造签名要牵动全部调用点与测试。
     * 构造后 select 还白送一个失效检测——{@code select()} 对未知模型是<b>静默忽略</b>的，
     * 所以 select 完比一下 {@code activeModelId()} 是不是等于要恢复的那个，
     * 不等就说明「这个模型现在用不了了」。不需要新增任何 API。
     * （那条静默忽略的行为由 {@code ProviderRegistryTest.selectUnknownModelIsIgnored} 钉着。）
     *
     * <p><b>必须在调用方建好通告器之后调用</b>：回退提示要经 {@code notice} 落进开场
     * scrollback（TUI 传 {@code state::pushInfo}，与权限模式的开场提示同一条路）或
     * stderr（headless）。
     *
     * <p><b>与 {@code -c} 正交</b>：模型记忆独立于会话恢复，不带 {@code -c} 的默认启动
     * 照样生效——那正是这个功能存在的理由。
     *
     * <p><b>回退时刻意不清掉盘上那条记录</b>，于是只要用户不再选一次模型，
     * 每次启动都会看到同一句「已回退」。这是<b>有意的</b>：清掉的代价是——你只是临时
     * 注释掉一个 key 跑一次，回头把 key 加回来，记忆已经没了。让提示重复出现，
     * 远好过替用户「忘掉」他明确选过的东西。
     *
     * <p><b>也该留在 {@code AgentTools.build} 之前（潜伏约束，今天还咬不到人）</b>：
     * {@code build} 会把 {@code registry.active().id()} <b>快照</b>进
     * {@code AgentRuntime.activeProviderId}。挪到 build 之后，跨家恢复时那份快照就是恢复<b>前</b>
     * 那一家。今天没有实际后果——读这个快照的只有 {@code AgentRuntime.client()}，
     * 而它<b>只在测试里</b>被调用；生产路径每回合现取
     * （{@code CodingAgent.submit} 走 {@code clientsByProvider.get(active.id())}）。
     * 写在这里是因为「哪天有人让生产代码用上 {@code client()}」和「哪天有人挪动这行」
     * 是两件独立的事，凑到一起才出事，而那时谁都不会想到看这个方法。
     */
    static void restoreLastModel(ProviderRegistry registry, Path root, Consumer<String> notice) {
        Optional<ModelPreference.Choice> remembered = ModelPreference.read(root);
        if (remembered.isEmpty()) {
            return;                            // 首次运行：走原有行为，一个字都不多说
        }
        ModelPreference.Choice choice = remembered.get();
        if (choice.providerId() != null) {
            // 新格式：精确按 provider + model 恢复，避免同名模型恢复到靠前的那家。
            registry.select(choice.providerId(), choice.modelId());
            if (!choice.modelId().equals(registry.activeModelId())
                    || !choice.providerId().equals(registry.active().id())) {
                notice.accept("• 上次用的模型 " + choice.providerId() + "/" + choice.modelId()
                        + " 现在不可用，已回退到 " + registry.active().id() + "/"
                        + registry.activeModelId() + "。");
            }
            return;
        }
        // 旧格式：只有裸 modelId，provider 未知，回退到「列表序靠前」的 provider（与旧行为一致）。
        String id = choice.modelId();
        registry.select(id);
        if (!id.equals(registry.activeModelId())) {
            notice.accept("• 上次用的模型 " + id + " 现在不可用，已回退到 "
                    + registry.activeModelId() + "。");
        }
    }

    /**
     * 是否带帮助启动选项（{@code -h} / {@code --help}）。
     *
     * <p><b>必须整串精确相等</b>：{@code -help}、{@code --h} 这类前缀拼写的参数不得误判
     * （与 {@link #hasBypassFlag} 同纪律）。
     */
    static boolean hasHelpFlag(String[] args) {
        for (String a : args) {
            if ("-h".equals(a) || "--help".equals(a)) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code -h} / {@code --help} 打印的用法说明。
     *
     * <p><b>「帮助不撒谎」契约</b>：这里列出的必须与实际能解析的启动参数一致——用户照着
     * 帮助敲了一个不存在的参数，就是我们的错。{@code StartupHelpTest.usageCoversAllFlags}
     * 钉着这条：新增启动参数时，本方法与该测试必须同步更新，漏一边测试就红。
     */
    static String usageText() {
        return """
                springai-code-tui —— 终端里的编码助手

                用法：java -jar springai-code-tui.jar [选项]

                选项：
                  -c, --continue                  恢复最近一次会话（按会话文件最后修改时间选取）
                  -p <提示词>                     非交互模式：跑一个回合，stdout 只输出最终回复（-p - 从 stdin 读）
                  --output-last-message <文件>    （-p 模式）最终回复同时写入该文件
                  --resume <会话id前缀>            恢复指定会话（id 前缀唯一即可；与 -c 互斥）
                  --permission-mode <模式>        起始权限档位：default / acceptEdits / plan
                                                  （也接受 --permission-mode=plan 写法；优先级低于
                                                  --dangerously-skip-permissions，高于配置文件 defaultMode）
                  --dangerously-skip-permissions  启动即跳过权限询问（deny 规则与内置危险检查仍生效）
                  --insert-lines                   scrollback 回退旧插行模式（默认纯滚动；崩溃修复对照用）
                  -h, --help                      显示本帮助并退出
                """;
    }

    /** 是否带续跑启动选项（仿 Claude Code 的 -c / --continue）。 */
    private static boolean hasContinueFlag(String[] args) {
        for (String a : args) {
            if ("-c".equals(a) || "--continue".equals(a)) {
                return true;
            }
        }
        return false;
    }

    static String presetFlagValue(String[] args) {
        String selected = null;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--")) break;
            if (!arg.equals("--preset") && !arg.startsWith("--preset=")) continue;
            if (selected != null) throw new IllegalArgumentException("只能指定一次 --preset");
            selected = arg.equals("--preset") ? (++i < args.length ? args[i] : "") : arg.substring(9);
            if (!selected.matches("[a-z][a-z0-9-]*")) throw new IllegalArgumentException("--preset 需要预设 ID");
        }
        return selected;
    }

    /** 提取 {@code --resume <id>} / {@code --resume=<id>} 的值；未给或下一个参数以 - 开头（视为选项、缺值）返回 null。 */
    static String resumeFlagValue(String[] args) {
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.equals("--resume")) {
                if (i + 1 >= args.length) {
                    log.warn("--resume 缺少会话 id 参数。");
                    return null;
                }
                if (args[i + 1].startsWith("-")) {
                    // 比 --permission-mode 的 -- 前缀更宽：单横线 -c 也是选项，否则「--resume -c」会把 -c 当 id、
                    // 再被冲突分支兜住，报错误导（用户以为 -c 是个会话名）。
                    log.warn("--resume 后面跟的是另一个选项（{}），当作没给值处理。", args[i + 1]);
                    return null;
                }
                return args[i + 1];
            }
            if (a.startsWith("--resume=")) {
                return a.substring("--resume=".length());
            }
        }
        return null;
    }

    /** -p 是否出现（main 在会话选择后据此分叉进 headless）。 */
    static boolean hasPrintFlag(String[] args) {
        return java.util.Arrays.asList(args).contains("-p");
    }

    /**
     * 提取 {@code -p} 的提示词：null=未给；{@code "-"}=stdin 哨兵（由 Runner 读全）；否则原文。
     * 非法（尾部缺值 / 下一参以 - 开头且非 - 本身 / 空白）抛 IllegalArgumentException——HeadlessRunner.run
     * 捕获后 stderr + 退出 1。与 {@link #resumeFlagValue} 的差异：{@code -} 本身在此是合法值（stdin），
     * 不能照抄「一律当选项」的判定。public：headless 包生产消费（非为测试放宽）。
     */
    public static String headlessPrompt(String[] args) {
        for (int i = 0; i < args.length; i++) {
            if (!"-p".equals(args[i])) {
                continue;
            }
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("-p 缺少提示词参数（长文本可用 -p - 从 stdin 读取）。");
            }
            String next = args[i + 1];
            if (!"-".equals(next) && next.startsWith("-")) {
                throw new IllegalArgumentException(
                        "-p 后面跟的是另一个选项（" + next + "）；长提示词可用 -p - 从 stdin 读取。");
            }
            if (!"-".equals(next) && next.isBlank()) {
                throw new IllegalArgumentException("-p 提示词为空。");
            }
            return next;
        }
        return null;
    }

    /** 提取 {@code --output-last-message <路径>} / {@code =路径}；未给或缺值返回 null（缺值 WARN 不算失败）。public：headless 包生产消费。 */
    public static String outputLastMessagePath(String[] args) {
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.equals("--output-last-message")) {
                if (i + 1 >= args.length || args[i + 1].startsWith("-")) {
                    log.warn("--output-last-message 缺少文件路径参数，忽略。");
                    return null;
                }
                return args[i + 1];
            }
            if (a.startsWith("--output-last-message=")) {
                String v = a.substring("--output-last-message=".length());
                return v.isBlank() ? null : v;
            }
        }
        return null;
    }

    /** 在合法 stem 集合内解析目标：精确命中优先，其次唯一前缀；零/多命中返回 null（调用方报错，不猜）。 */
    static String resolveResumeTarget(List<String> candidateIds, String input) {
        if (input == null || input.isBlank() || candidateIds.isEmpty()) {
            return null;
        }
        if (candidateIds.contains(input)) {
            return input;
        }
        List<String> matches = candidateIds.stream().filter(id -> id.startsWith(input)).toList();
        return matches.size() == 1 ? matches.get(0) : null;
    }

    /**
     * 是否带「跳过权限检查」启动选项（仿 Claude Code 的 {@code --dangerously-skip-permissions}）。
     *
     * <p><b>必须整串精确相等</b>：前缀相近的参数（{@code --dangerously-skip}）不得误判成开了裸奔模式。
     *
     * <p><b>它只决定「起步于 BYPASS」，不再是唯一入口</b>：BYPASS 已在 {@code Shift+Tab} 环上四档平权
     * （见 {@link PermissionMode#next()}），运行期不带本参数也切得进去。本参数保留的意义只剩
     * 「启动即裸奔」——半无人值守的脚本化启动仍需要它。
     */
    static boolean hasBypassFlag(String[] args) {
        for (String a : args) {
            if ("--dangerously-skip-permissions".equals(a)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 解析 {@code --permission-mode <值>} 或 {@code --permission-mode=<值>}；无/非法/想进 BYPASS 一律返回 null
     * （调用方回退到配置文件的 {@code defaultMode}）。
     *
     * <p><b>刻意不认 {@code bypass}</b>：<b>启动即裸奔</b>只该有一个显眼的开关
     * （{@code --dangerously-skip-permissions}）。这里认了它，那道开关就多出一个不显眼的同义词——
     * 用户看着命令行以为只是「选了个模式」。运行期切进 BYPASS 是另一回事：用户当面按 {@code Shift+Tab}、
     * 在场、有意图，那条路四档平权、不受本方法约束。
     *
     * <p><b>必须整串精确相等</b>：{@code --permission-modex} 这种前缀相近的参数不得误判
     * （与 {@link #hasBypassFlag} 同纪律）。
     */
    static PermissionMode startupMode(String[] args) {
        String raw = null;
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (PERMISSION_MODE_FLAG.equals(a)) {
                if (i + 1 >= args.length) {
                    return null;                       // 缺值：别读到越界，也别猜
                }
                // 下一个参数是另一个选项（如 `--permission-mode --continue`）→ 当缺值处理。
                // 否则会把 `--continue` 当成模式名，认不出后静默回退——而 hasContinueFlag 仍会
                // 独立扫到它，于是「模式被忽略、continue 照常生效」，用户看不出自己漏写了值。
                if (args[i + 1] != null && args[i + 1].startsWith("--")) {
                    log.warn("--permission-mode 后面跟的是另一个选项（{}），当作没给值处理。", args[i + 1]);
                    return null;
                }
                raw = args[i + 1];
                break;
            }
            if (a != null && a.startsWith(PERMISSION_MODE_FLAG + "=")) {
                raw = a.substring(PERMISSION_MODE_FLAG.length() + 1);
                break;
            }
        }
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.trim();
        if (PermissionMode.BYPASS.name().equalsIgnoreCase(v)) {
            log.warn("--permission-mode 不接受 bypass：--dangerously-skip-permissions 已经是"
                    + "「启动即进该档」的写法，不再设第二条等价路径（运行期 Shift+Tab 切进去是允许的）。已忽略。");
            return null;
        }
        for (PermissionMode m : PermissionMode.values()) {
            if (m.name().equalsIgnoreCase(v)) {
                return m;
            }
        }
        if ("acceptEdits".equalsIgnoreCase(v)) {       // 兼容 Claude Code 风格的小驼峰
            return PermissionMode.ACCEPT_EDITS;
        }
        log.warn("未知 --permission-mode='{}'，已忽略。可选值：default / acceptEdits / plan。", v);
        return null;
    }

}
