package io.github.javaside.springai.codetui.agent.skill;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.function.FunctionToolCallback;
import org.springframework.ai.tool.metadata.ToolMetadata;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * ReloadableSkillTool —— 名为 {@code Skill} 的<b>稳定代理</b> {@link ToolCallback}，支持运行期热加载与启用 / 禁用。
 *
 * <p><b>为何是代理</b>：{@link SkillToolFactory} 按 {@link SkillCatalog} 的胜者表构建的 {@code Skill} 工具把
 * 「可用技能列表」快照进工具描述（{@code <available_skills>…</available_skills>}）与可执行的技能 map——都是
 * <b>build 时</b>固定的。
 * 而 {@code SkillsTool} 一旦经 {@code .defaultTools(...)} 烘焙进 {@link org.springframework.ai.chat.client.ChatClient}
 * 便无法再增删。若想「运行中新增 {@code SKILL.md} 不重启也能被模型看到」，只能靠一个<b>实例恒定、内部可换</b>的代理：
 * <ul>
 *   <li>已核实 Spring AI 的 {@code DefaultToolCallingManager.resolveToolDefinitions} <b>每次请求</b>都 stream
 *       已注册的 {@code ToolCallback} 实例、逐个现调 {@link #getToolDefinition()}；</li>
 *   <li>故本代理每次把 {@code getToolDefinition()} / {@code call()} 转发给「当前」重载出的 delegate，
 *       {@link #reload()} 后下一次请求模型即看到最新技能——无需重建任何 ChatClient。</li>
 * </ul>
 *
 * <p><b>始终注册（支持从零）</b>：即便启动时零技能，本代理也会被注册（delegate 退化为 {@code emptyDelegate} 的空
 * {@code Skill} 工具），这样 {@code /reload} 才能把「第一个新增技能」热加载出来。代价是空技能时上下文里多一个
 * {@code <available_skills>} 为空的 {@code Skill} 工具——很轻微，换来的是从零起步也能热加载。
 * 这与 {@link SkillCatalog}「零技能不注册工具」的取舍不同：那是给一次性装配用的，本代理是给可重载场景用的。
 * 全部技能被禁用同理：代理仍在，{@code /skills} 面板才能把它们再启用。
 *
 * <p><b>启用 / 禁用</b>：禁用项在<b>装载期</b>就被 {@link SkillCatalog} 排除出 delegate——模型看到的描述里没有它、
 * delegate 的技能表里也没有它（模型侧零残留，上下文也随之下沉）。{@link #call} 的拦截只为两种兜底：
 * 回合中途被禁用（本次请求的描述里还有它、下一次才没有），以及 {@code -c} 恢复的旧会话里模型凭记忆去调。
 * 禁用集落盘在 {@link SkillEnablementStore}（{@code <root>/.codetui/skills.json}，仅项目级）。
 * 本代理进 {@code decoratedList}，<b>子 agent 拿到的是同一个实例</b>——启停对主 / 子 agent 同时生效。
 *
 * <p><b>并发</b>：{@link #reload()} 与 {@link #setDisabled} 由 UI 线程调用；delegate 与清单用 {@code volatile}
 * 快照原子替换，转发方读到的始终是一致的一组（列表 + delegate + 禁用名）。纯本地文件 IO。
 */
public final class ReloadableSkillTool implements ToolCallback {

    /**
     * delegate、清单、<b>修复后工具定义</b>与当前清单内的禁用名的一致快照——volatile 整体替换，避免读到
     * 「新列表 + 旧 delegate/旧定义」的错配。定义在 reload 时算好缓存：getToolDefinition()
     * 每次请求都会被调用，正则修复不应反复执行。
     */
    private record Snapshot(List<SkillInfo> infos, ToolCallback delegate, ToolDefinition definition, Set<String> disabled) {
    }

    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    private final Supplier<SkillCatalog.Loaded> loader;   // 注入的装载源（生产=真实六层；测试=临时目录六层）
    private final SkillEnablementStore enablement;        // 禁用集；loader 每次重扫都从它现取
    private volatile Snapshot snapshot;

    /** 生产构造：项目根 + 真实 {@code ~} + {@code <root>/.codetui/skills.json}。构造即做一次 {@link #reload()}。 */
    public ReloadableSkillTool(Path projectRoot) {
        this(projectRoot, null, SkillEnablementStore.load(projectRoot));
    }

    /**
     * 测试构造：注入项目根 + 假 home（{@code @TempDir}），隔离真实 {@code ~} 下三层用户级目录
     * （{@code .codetui} / {@code .claude} / {@code .agents}）；禁用集仅内存、不落盘。
     *
     * <p><b>内部类型</b>：升 public 仅为跨包装配，勿在 agent 包外依赖。
     */
    public static ReloadableSkillTool forTest(Path projectRoot, Path homeDir) {
        return new ReloadableSkillTool(projectRoot, homeDir, SkillEnablementStore.inMemory());
    }

    /** 测试构造：显式注入 store（验证「禁用落盘 → 新实例读到」的生产路径）。 */
    static ReloadableSkillTool forTest(Path projectRoot, Path homeDir, SkillEnablementStore store) {
        return new ReloadableSkillTool(projectRoot, homeDir, store);
    }

    private ReloadableSkillTool(Path projectRoot, Path homeDir, SkillEnablementStore store) {
        this.enablement = store;
        Path home = (homeDir != null) ? homeDir : SkillCatalog.homeDir();
        this.loader = () -> SkillCatalog.load(projectRoot, home, store.disabled());
        reload();
    }

    /**
     * 重扫六层技能目录（按当前禁用集过滤），原子替换 delegate 与清单。
     * 有启用技能→真 {@code Skill} 工具；零技能或全部禁用→空 {@code Skill} 工具（两种文案分开，不说谎）。
     *
     * <p>块标量修复：库把 {@code description: >} 折叠块标量解析成裸 {@code \">\"} 且把带冒号续行当
     * 幽灵 key 烘进工具描述（见 {@link SkillFrontmatterRepair}）——这里按 {@code descriptionFixes}
     * 一次性重建损坏的 {@code <skill>} 块并缓存，模型看到的 {@code <available_skills>} 即为真实描述。
     */
    public void reload() {
        SkillCatalog.Loaded loaded = loader.get();
        Set<String> disabled = loaded.skills().stream().filter(s -> !s.enabled()).map(SkillInfo::name)
                .collect(Collectors.toUnmodifiableSet());
        ToolCallback delegate = (loaded.tool() != null) ? loaded.tool() : emptyDelegate(loaded.skills().isEmpty());
        this.snapshot = new Snapshot(loaded.skills(), delegate, repairedDefinition(delegate, loaded.descriptionFixes()), disabled);
    }

    /**
     * 启用 / 禁用一个技能：改 store → 重扫 → 落盘，三步都同步完成，模型下一次请求即看到新清单。
     *
     * @return 名字不在当前清单 → {@code (false, false)} 且 store 不动；否则 {@code applied=true}，
     *         {@code persisted} 如实反映本次落盘结果（false 表示仅本次运行生效）。
     *         <b>同态切换也落盘</b>：上次写失败后内存态已是目标态，不重试就会把「没记下」误报成「已持久化」。
     */
    public SkillToggleResult setDisabled(String name, boolean disabled) {
        if (snapshot.infos().stream().noneMatch(s -> s.name().equals(name))) {
            return new SkillToggleResult(false, false);
        }
        if (enablement.setDisabled(name, disabled)) {
            reload();
        }
        return new SkillToggleResult(true, enablement.save());
    }

    /** 该技能当前是否被禁用（只认当前清单内的名字）。供手动 {@code /skill} 注入前的守卫使用。 */
    public boolean isDisabled(String name) {
        return snapshot.disabled().contains(name);
    }

    /** 无修复项时原样透传 delegate 的定义；有则仅替换 description（name/inputSchema 不动）。 */
    private static ToolDefinition repairedDefinition(ToolCallback delegate, Map<String, String> fixes) {
        ToolDefinition raw = delegate.getToolDefinition();
        if (fixes.isEmpty()) {
            return raw;
        }
        String repaired = SkillFrontmatterRepair.repairAvailableSkills(raw.description(), fixes);
        return repaired.equals(raw.description()) ? raw : new RepairedDefinition(raw, repaired);
    }

    /** 当前技能清单（{@code /skills} 面板 / {@code /skill} 选择器）；含禁用项（{@code enabled=false}），随最近一次 {@link #reload()} 变化。 */
    public List<SkillInfo> skills() {
        return snapshot.infos();
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return snapshot.definition();
    }

    // ── 修复后的工具定义 ─────────────────────────────────────────────────

    /** 只换 description 的定义包装：name 与 inputSchema 透传 delegate（库生成的 JSON schema 不动）。 */
    private record RepairedDefinition(ToolDefinition delegate, String description) implements ToolDefinition {
        @Override
        public String name() {
            return delegate.name();
        }

        @Override
        public String inputSchema() {
            return delegate.inputSchema();
        }
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return snapshot.delegate().getToolMetadata();
    }

    @Override
    public String call(String toolInput) {
        Snapshot current = snapshot;   // 只读一次：禁用集与 delegate 必须出自同一代（中间可能被 UI 线程 reload 换掉）
        return intercept(current, toolInput, () -> current.delegate().call(toolInput));
    }

    @Override
    public String call(String toolInput, ToolContext toolContext) {
        Snapshot current = snapshot;
        return intercept(current, toolInput, () -> current.delegate().call(toolInput, toolContext));
    }

    /**
     * 对刚被禁用、但模型本次请求的描述里还有（或凭旧会话记忆去调）的技能给一句指路提示，不让它反复重试；
     * 其余一律转发 delegate。入参不是合法 {@code {"command":…}} 时也转发——怎么报错由 delegate 决定，保持库的原行为。
     */
    private static String intercept(Snapshot current, String toolInput, Supplier<String> forward) {
        String name = commandOf(toolInput);
        if (name != null && current.disabled().contains(name)) {
            return "技能 " + name + " 已被用户禁用（/skills 面板可启用），不要重试，按无此技能处理。";
        }
        return forward.get();
    }

    /** 取 SkillsInput 的 {@code command}；解析不出（非 JSON、缺字段、非字符串）返回 {@code null}。 */
    private static String commandOf(String toolInput) {
        try {
            JsonNode command = MAPPER.readTree(toolInput).get("command");
            return (command != null && command.isString()) ? command.stringValue() : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    // ── 空技能兜底 delegate ───────────────────────────────────────────────

    /** 空 {@code Skill} 工具的入参（与真 {@code SkillsTool} 一致的 {@code command} 字段，供模型/手动路径调用形态统一）。 */
    private record EmptyInput(String command) {
    }

    /**
     * 零技能 / 全部禁用时的兜底 delegate：名 {@code Skill}、{@code <available_skills>} 为空、调用返回可读提示。
     * 真 {@code SkillsTool.build()} 在零技能时会抛 {@code At least one skill must be configured}，故这里自造一个。
     *
     * @param noSkillsOnDisk true = 六层目录本来就没有技能（教用户往哪放文件）；false = 有技能但全被禁用（指路 /skills）
     */
    private static ToolCallback emptyDelegate(boolean noSkillsOnDisk) {
        String hint = noSkillsOnDisk
                ? "当前没有可用技能（技能目录为空）。请在 ~/.codetui/skills/<名>/SKILL.md、"
                        + "~/.claude/skills/<名>/SKILL.md 或 ~/.agents/skills/<名>/SKILL.md"
                        + "（或项目根下对应目录）放入技能后，用 /reload 重新加载。"
                : "当前技能已全部被禁用，无可用技能。可在 /skills 面板重新启用。";
        return FunctionToolCallback.builder("Skill",
                        (EmptyInput in, ToolContext ctx) -> hint)
                .description("""
                        Execute a skill within the main conversation.

                        <available_skills>
                        (当前无可用技能)
                        </available_skills>
                        """)
                .inputType(EmptyInput.class)
                .build();
    }
}
