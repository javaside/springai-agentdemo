package io.github.javaside.springai.codetui.agent.seam;

import io.github.javaside.springai.codetui.agent.goal.GoalEvaluationRunner;
import io.github.javaside.springai.codetui.agent.goal.GoalEvaluator;
import io.github.javaside.springai.codetui.agent.goal.GoalManager;
import io.github.javaside.springai.codetui.agent.goal.GoalTurnMaterial;
import io.github.javaside.springai.codetui.agent.llm.ProviderModel;
import io.github.javaside.springai.codetui.agent.mcp.McpRegistry;
import io.github.javaside.springai.codetui.agent.media.ModelCapabilities;
import io.github.javaside.springai.codetui.agent.permission.PermissionMode;
import io.github.javaside.springai.codetui.agent.permission.PermissionRule;
import io.github.javaside.springai.codetui.agent.skill.SkillInfo;
import io.github.javaside.springai.codetui.agent.skill.SkillToggleResult;
import io.github.javaside.springai.codetui.agent.subagent.AgentInfo;
import io.github.javaside.springai.codetui.agent.session.ContextStats;
import io.github.javaside.springai.codetui.agent.thinking.ModelThinkingSettings;
import io.github.javaside.springai.codetui.agent.thinking.ThinkingConfig;
import io.github.javaside.springai.codetui.ui.update.UiChangeListener;
import reactor.core.Disposable;

import java.util.List;
import java.util.Optional;

/** 提交一次对话，返回可取消句柄。CodingAgent 实现它；骨架期用回显桩实现（返回 null）。 */
public interface SubmitHandler {
    Disposable submit(String text);

    /**
     * 接上 Agent 侧外部状态源的 UI 变化监听（事件驱动 UI 的 Task 4）。
     *
     * <p>{@code CodingAgent} 把同一 listener fan-out 到 {@code Interjections}、
     * {@code SubagentRunner}、{@code BackgroundTaskRegistry}、{@code McpRegistry}。
     * <b>刻意不含 {@code ConversationState}</b>——View 直接绑它，门面不得代绑
     * （绑两次等于同一通知进 coordinator 两次，批次翻倍）。
     *
     * <p>默认 no-op：既有匿名桩 / 回显桩 / 测试桩不破坏。
     *
     * @param listener dirty-bit 监听；null 由落地端归一成 no-op
     */
    default void setUiChangeListener(UiChangeListener listener) { }

    /**
     * 带指定技能提交：发送前先调用该技能工具、把正文注入到 text 前。
     * skillName 为 null 时等价 {@link #submit(String)}。默认实现委托无技能提交，便于桩省略。
     *
     * @param text      用户输入的原文
     * @param skillName {@code /skill} 挂载的技能名；null = 不挂载
     * @return 可用于 Esc 取消的 handle
     */
    default Disposable submit(String text, String skillName) { return submit(text); }

    // ── 模型选择（/model 选择器用；默认空实现，便于回显桩/测试桩省略） ──
    /** 可选模型列表（每条带 provider 归属，见 {@link ProviderModel}）。
     *
     * @return 全部可用模型
     */
    default List<ProviderModel> models() { return List.of(); }

    /** 当前使用的模型 id（裸 id，用于欢迎横幅/视觉判断等不关心 provider 的场合）。
     *
     * @return 模型 id
     */
    default String currentModel() { return ""; }

    /** 当前模型的 provider 专属输入能力；附件闸门必须用它，不能仅凭裸 modelId 判断。 */
    default ModelCapabilities currentModelCapabilities() { return ModelCapabilities.TEXT_ONLY; }

    /** 当前使用模型的 provider id（模型选择器/思考强度显示需要精确区分同名模型）。
     *
     * @return provider id
     */
    default String currentProviderId() { return ""; }

    /** 切换到指定 provider 下的指定模型（对后续回合生效）。
     *
     * @param providerId 目标 provider
     * @param modelId    目标模型
     */
    default void selectModel(String providerId, String modelId) { }

    /** 读取某 provider 下某模型的思考设置与能力；默认 null（回显桩/测试桩）。
     *
     * @param providerId 目标 provider
     * @param modelId    目标模型
     * @return 思考设置与能力；不支持时为 null
     */
    default ModelThinkingSettings thinkingSettings(String providerId, String modelId) { return null; }

    /** 保存某 provider 下某模型的思考设置；返回写盘是否成功。默认 false。
     *
     * @param providerId 目标 provider
     * @param modelId    目标模型
     * @param config     要保存的思考配置；DEFAULT 语义是删记录
     * @return 写盘是否成功
     */
    default boolean saveThinkingSettings(String providerId, String modelId, ThinkingConfig config) { return false; }

    /** 手动压缩会话历史（/compact）。默认空实现，便于回显桩/测试桩省略。 */
    default void compact() { }

    /** {@code /clear}：切到一个全新空会话（旧会话留盘可 -c 恢复）。默认空实现，便于回显桩/测试桩省略。 */
    default void clearContext() { }

    /** 当前会话上下文用量快照（/context）。默认空快照，便于回显桩/测试桩省略。 */
    default ContextStats contextStats() { return ContextStats.empty(); }

    /** 仅取已发布的检索状态，面板渲染不得发起请求。 */
    default io.github.javaside.springai.codetui.agent.preset.PresetRegistry presets() { return null; }
    default String searchStatus() { return ""; }
    default java.util.List<String> toolStatus() { return java.util.List.of("未装配工具目录"); }

    default io.github.javaside.springai.codetui.agent.session.ToolTurn.Summary lastToolTurn() { return null; }

    /** 只在显式 /context 时读取，避免状态栏刷新触发全量定义估算。 */
    default List<io.github.javaside.springai.codetui.agent.session.ToolCost> toolCosts() { return List.of(); }

    /** 当前技能清单（/skills 面板 / /skill 选择器）。含禁用项（enabled=false），面板据此画 ✓/○。默认空，便于回显桩/测试桩省略。 */
    default List<SkillInfo> skills() { return List.of(); }

    /**
     * 启用 / 禁用一个技能（{@code /skills} 面板 Enter/空格）。默认 {@code (false, false)} = 未应用
     * （回显桩/测试桩）；生产实现同步完成「改状态 → 重扫 → 落盘」，模型下一次请求即生效。
     *
     * @param name    技能名（frontmatter name）
     * @param enabled 目标状态
     * @return 是否已应用、是否已持久化（persisted=false 表示仅本次运行生效，调用方须提示）
     */
    default SkillToggleResult setSkillEnabled(String name, boolean enabled) { return new SkillToggleResult(false, false); }

    /** 重新扫描技能目录（/reload），使运行中新增/删除的技能生效。默认空实现，便于回显桩/测试桩省略。 */
    default void reloadSkills() { }

    /**
     * 最近一次子 agent 装载的摘要行（{@code /reload} 输出用：「子 agent：共 M 个（内置 B · 自定义文件 N…）」，
     * 口径见 {@code SubagentReloader.summary}）。默认<b>空串 = 无自定义子 agent 装配</b>
     * （回显桩/测试桩/单-client 桩路径），调用方据此跳过整行输出，不打印无信息的空行。
     */
    default String subagentsSummary() { return ""; }

    /**
     * 当前全部可用子 agent 清单（{@code /agents} 展示：一行 name + 来源层标签、一行 description）。
     * 含内置与六层自定义、同名覆盖后的胜者；返回类型引用 {@code agent.subagent} 包——
     * {@link #skills()} 返回 skill 包 {@code SkillInfo} 的同款跨包先例，seam 本就是 UI↔agent 的桥。
     * 默认空列表，便于回显桩/测试桩省略。
     */
    default List<AgentInfo> agents() { return List.of(); }

    /**
     * 是否仍有在飞子 agent（上一回合被取消后可能仍在跑、且其迟到写入会污染会话）。
     * UI 的 busy 闸门据此把 {@code /continue} 等新回合排队而非立即起跑，避免两回合并发写同一会话。
     * 默认 false，便于回显桩/测试桩省略。
     */
    default boolean hasInFlightSubagents() { return false; }

    /**
     * 启动期还在后台连接的 MCP server 数（状态栏后缀用）。
     *
     * <p><b>刻意不进 busy 闸门</b>：MCP 连接不该拦住用户发消息——那正是把它挪到后台要换来的东西。
     * 这个数只用来解释「为什么现在还看不到 MCP 工具」。
     */
    default int connectingMcpCount() { return 0; }

    // ── 后台子 agent（/tasks 面板与自动送达用；默认空实现，便于回显桩/测试桩省略） ──

    /** 已结束、可送达、尚未消费的后台任务结果（供自动送达判定）。 */
    default List<BackgroundResult> completedBackgroundTasks() { return List.of(); }

    /** 标记某个后台任务的结果已交给模型。返回是否本次真的完成了标记（互斥闸，见注册表）。
     *
     * @param taskId 后台任务 id
     * @return 是否本次真的完成了标记
     */
    default boolean markBackgroundConsumed(String taskId) { return false; }

    /** 终止一个运行中的后台任务（/tasks 面板的 k 键）。
     *
     * @param taskId 后台任务 id
     * @return 是否真的改变了状态；已结束返回 false
     */
    default boolean killBackgroundTask(String taskId) { return false; }

    /**
     * 终止全部后台任务（{@code /clear} 与退出都会先调它）。
     *
     * <p><b>落地端不得在这里关线程池</b>：{@code ThreadPoolExecutor} 一关就是终态、不可复用，
     * 而后台模式只在装配期启用一次——{@code /clear} 上关了池，这个进程此后就再也派不出后台任务了。
     * 正确做法是打断旧线程后<b>重建</b>一个新池，见 {@code SubagentRunner.restartBackground}。
     * 真正的关池是 {@link #shutdownBackground()}，只在退出时走。
     */
    default void killAllBackgroundTasks() { }

    /**
     * 退出时的后台清理：<b>终止全部任务 + 关闭线程池</b>（终态，走有界 2s 收尾）。
     *
     * <p><b>调用方只调这一个，不要先调 {@link #killAllBackgroundTasks()}</b>：那个方法会
     * <b>重建</b>线程池，把在飞任务所在的池换掉；随后这里的 awaitTermination 就等在一个空池上、
     * 0ms 返回，真正在跑的子 agent 一秒宽限都拿不到（若正卡在 Write 中间会被切成半个文件）。
     * 终止任务这件事由落地端在本方法内一并完成。
     *
     * <p>与 {@link #killAllBackgroundTasks()} 的分工：那个是「停掉这批、进程还要继续用」
     * （{@code /clear} 走它，故重建池）；这个是「不会再有下一批了」。
     */
    default void shutdownBackground() { }

    /**
     * {@code /continue} 用的后台任务摘要——拼进提示词，让模型知道哪些活正在做 / 已经做完。
     *
     * <p><b>为什么由门面出而不是让 UI 读自己的镜像</b>：{@code ConversationState} 里那份
     * {@code BackgroundView} 是<b>显示镜像</b>，注册表才是「唯一并发真相源」。
     * 用一个为渲染而生的副本去构造喂给模型的指令，等于让它承担正确性责任。
     *
     * <p>无需提醒时返回<b>空串</b>，调用方据此保持提示词一个字不变。
     * 默认空串，便于回显桩/测试桩省略。
     */
    default String backgroundDigestForContinue() { return ""; }

    // ── /goal 自主循环（goal 面板与评估调度用；默认 null=无 goal 子系统，桩/回显实现零改动） ──

    /** goal 状态机（UI goal 槽的唯一取用口；未装配为 {@code null}，调用方自行降级）。 */
    default GoalManager goal() { return null; }

    /** 评估调度器（单线程 daemon + 超时归类）；未装配为 {@code null}。 */
    default GoalEvaluationRunner goalRunner() { return null; }

    /** 评估器（裸 client 四行协议）；未装配为 {@code null}。 */
    default GoalEvaluator goalEvaluator() { return null; }

    /**
     * 一轮结束后的评估素材（会话尾倒扫：末条 assistant 文本 / 工具调用数 / 用户插话原文）。
     * 默认 {@code null}——未装配 goal 时评估调度方本就不会来取。
     */
    default GoalTurnMaterial collectGoalMaterial() { return null; }

    /**
     * 一条可送达的后台任务结果。<b>刻意是 UI 层能直接消费的扁平结构</b>——
     * 不让 UI 去 import agent.background 包的领域类型，接缝两侧各自演进。
     *
     * @param taskId      后台任务 id
     * @param agentName   subagent_type
     * @param description 委派时给的简述
     * @param result      结果正文（已由 {@code TaskResultStore} 限幅）
     * @param ok          true = 正常完成，false = 执行失败
     */
    record BackgroundResult(String taskId, String agentName, String description,
                            String result, boolean ok) { }

    // ── MCP 管理（/mcp 面板用；默认空实现，便于回显桩/测试桩省略） ──
    /** 已安装 MCP server 视图（含禁用项）。 */
    default List<McpRegistry.ServerView> mcpServers() { return List.of(); }

    /** 启用（含连接，阻塞秒级——调用方放后台线程）。null 表示无 MCP 支持。
     *
     * @param name server 逻辑名
     * @return 切换结果；无 MCP 支持时为 null
     */
    default McpRegistry.ToggleResult enableMcp(String name) { return null; }

    /** 禁用（即时完成）。null 表示无 MCP 支持。
     *
     * @param name server 逻辑名
     * @return 切换结果；无 MCP 支持时为 null
     */
    default McpRegistry.ToggleResult disableMcp(String name) { return null; }

    /**
     * 重载两层 {@code mcp.json}（{@code /reload} 与 {@code /mcp} 面板 r 键；diff 语义见
     * {@link McpRegistry#reload()}——新增/删除/参数变更即时生效，未变条目不闪断）。
     * 新起连接在后台，本方法本身毫秒级返回。null 表示无 MCP 支持。
     */
    default McpRegistry.ReloadResult reloadMcp() { return null; }

    // ── 生命周期钩子（/hooks 面板用；默认 null=未装配，桩/回显实现零改动） ──
    /**
     * 钩子注册表（{@code mcpServers()} 同款门面）：{@code /hooks} 面板经它读钩子表、翻项目层信任态。
     * 未装配为 {@code null}，调用方自行降级；信任翻转对装饰链（Pre/Post）与 Stop 提交即时生效
     * （registry 是活单实例，见 {@code HookRegistry}）。
     */
    default io.github.javaside.springai.codetui.agent.hooks.HookRegistry hookRegistry() { return null; }

    // ── 权限管理（/permissions 与 Shift+Tab 用；默认空实现，便于回显桩/测试桩省略） ──
    /** 当前权限模式（状态栏与面板显示）。默认非空，状态栏不必判 null。 */
    default PermissionMode permissionMode() { return PermissionMode.DEFAULT; }

    /** 循环到下一个模式（Shift+Tab），返回<b>实际</b>生效的新模式（未获授权时可能原地不动）。 */
    default PermissionMode cyclePermissionMode() { return permissionMode(); }

    /** 当前生效的全部规则（{@code /permissions} 面板展示）。 */
    default List<PermissionRule> permissionRules() { return List.of(); }

    /**
     * 删一条规则（{@code /permissions} 面板用）。默认 false，便于回显桩/测试桩省略。
     *
     * <p>落地端须<b>同时</b>更新落盘文件与内存规则表——只改一处会让面板与实际判定分家。
     *
     * @param rule 要删除的规则（按 equals 匹配，scope 是分量之一故不会摘错层）
     * @return 是否真的删掉了
     */
    default boolean removePermissionRule(PermissionRule rule) { return false; }

    // ── 插话（回合进行中输入的消息，不打断回合、随下一次模型调用送达） ──

    /** 忙时提交一条插话：不打断回合，随下一次模型调用送达。默认无操作（桩）。
     *
     * @param text 插话原文
     */
    default void interject(String text) { }

    /** 尚未送达模型的插话条数（状态栏用）。 */
    default int pendingInterjections() { return 0; }

    /**
     * 取走<b>尚未送达</b>的插话，供回合末兜底出队。
     *
     * <p>刻意不取已送达的那条——它归回合末补历史。两者若共用一个方法，回合末谁先跑到谁拿走，
     * UI 先拿走的话那句话会被当成新回合再发一遍，模型看到两次。
     */
    default List<String> takePendingInterjections() { return List.of(); }

    /**
     * Esc 取消回合时取走<b>全部</b>插话（含已送达的），调用方回填输入框而非丢弃。
     *
     * <p>已送达那条在取消路径上必须交还：取消走 {@code doOnCancel}，补历史的
     * {@code handleComplete} 根本不跑，不还给用户那句话就凭空消失。
     */
    default List<String> takeBackInterjections() { return List.of(); }

    /**
     * Ctrl+Z 撤回<b>最后一条未送达</b>的插话，调用方回填输入框而非丢弃。
     *
     * <p>与 {@link #takeBackInterjections} 的分工：那个是 Esc 的「都别跑了」（整回合取消、含已送达的全交还）；
     * 这个是「刚才那句不算」——只退一步，且只退未送达的，已送达那条归补历史。
     * 默认 empty（桩），便于回显桩/测试桩省略。
     */
    default Optional<String> takeBackLastInterjection() { return Optional.empty(); }

    /**
     * 未送达插话的<b>非破坏性</b>快照，供输入框上方的面板每次 render 读取（形状同排队面板）。
     *
     * <p>与 {@link #takePendingInterjections()} 只差一个字：那个<b>取走</b>，这个只<b>看</b>。
     * 面板接错到取走那个上，每次 render 都把队列清空一次。
     */
    default List<String> pendingInterjectionTexts() { return List.of(); }

    // ── 会话管理（/resume 面板与 /fork 用；默认空实现，便于回显桩/测试桩省略） ──

    /** 当前会话 id（★ 行标记与 /fork 源）。 */
    default String currentSessionId() { return ""; }

    /** 切到指定会话（与 {@link #clearContext()} 同一套会话级清理）。调用方保证空闲时调用。 */
    default void switchContext(String targetSessionId) { }

    /** 目标会话是否存在（含损坏文件视为不存在）。恢复前验证用。 */
    default boolean sessionExists(String sessionId) { return false; }

    /** 分叉：复制源会话事件到新 id 并返回之；源空/不存在返回 empty。 */
    default java.util.Optional<String> forkSession(String sourceId) { return java.util.Optional.empty(); }

    /** 删除一个会话（文件尽力删除；调用方以重新 scan 复核真实结果）。 */
    default void deleteSession(String sessionId) { }

    /** 指定会话的消息列表（恢复回放用；等价启动期 getMessages）。 */
    default List<org.springframework.ai.chat.messages.Message> sessionMessages(String sessionId) { return List.of(); }
}
