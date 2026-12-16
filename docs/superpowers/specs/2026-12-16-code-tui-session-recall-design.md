# code-tui 接入官方会话召回工具 `conversation_search`（设计稿）

- 日期：2026-12-16
- 分支：`feature/session-recall-tool`
- 状态：2026-12-16 用户在三选一里选了「实施召回工具接线 + 修正文档（推荐）」。

## 1. 意图与动机

code-tui 的会话压缩在 2026-11-21 升级 spring-ai 2.1.0（`6c049ac5`）后已是 **append-only**：压缩只追加
`COMPACTION` 边界 + 合成摘要，被覆盖的事件原地留在日志里。官方为此配了召回工具 `SessionRecallTools`
（`@Tool(name = "conversation_search")`），让模型把已不在上下文里的原文搜回来。code-tui **没有挂**它
（`AgentTools.java:118-122` javadoc 记了「为何不挂」），理由是迁移前「压缩销毁式、日志里根本没有原文」。
迁移后该理由已不成立：存储层已就绪，只差接线。

## 2. 已核实的事实依据

### 2.1 官方 2.1.0 session 模块（来源：`spring-ai-session-2.1.0-sources.jar`）

| 事实 | 出处 |
|---|---|
| 日志 append-only："nothing updates, moves or removes an event, and a compaction is recorded by appending" | `SessionRepository` 类注释 |
| 压缩 = `appendEvents(sid, boundary+summary, expectedVersion)` CAS 追加，冲突 rebase ≤2 次 | `DefaultSessionService.compact` L184-244 |
| 边界 payload 按 **id** 列 `pinnedEventIds / summaryEventIds / preservedEventIds / coveredEventCount / tokensEstimatedSaved / strategy` | `CompactionBoundary.toPayload` L96-105 |
| 活跃视图 = pinned → summary → preserved → 边界之后追加的全部；被覆盖事件留日志 | `CompactionBoundary.project` L155-186 |
| `EventFilter.all()` 读全日志；`searchEvents` default = `query.apply(findEvents(sid, all()))` | `EventFilter.all` L73、`SessionRepository.searchEvents` L158 |
| `EventQuery.matches`：仅 `MESSAGE` 且非 synthetic，按 `getMessage().getText()` 忽略大小写子串匹配（tool 结果搜不到） | `EventQuery` L155-176 |
| `SessionRecallTools.builder(sessionService).pageSize(n).maxTextLength(n).build()`；工具方法 `conversationSearch(keywords, matchMode, page, ToolContext)` | `javap -p` 实测 |
| 工具从 **ToolContext** 读 `SESSION_ID_CONTEXT_KEY = "chat_memory_conversation_id"`，缺失返回 `Error: conversation_search is unavailable, no session id was provided in the tool context.` | `javap -constants` 实测 |
| `SessionMemoryAdvisor.before()` 只往 advisor context 写 `chat_memory_request_event_id`，**不写 toolContext** | 字节码偏移 206-220 实测 |
| 官方把 session id 放进 toolContext 的地方是 `SessionTurnAdvisor.withSessionIdInToolContext`：`put(SESSION_ID_CONTEXT_KEY, sid)`，且「调用方已设的值优先」 | `SessionTurnAdvisor` L238-251 |
| `SessionTurnAdvisor` 另外还：建会话、补未应答 tool_call、存 returnDirect 结果、跑压缩 | `SessionTurnAdvisor` 类注释 L72-97 |

### 2.2 code-tui 现状（来源：本仓库源码 + 刚跑的测试）

| 事实 | 出处 |
|---|---|
| `FileSessionRepository implements HistoryRewritingRepository extends SessionRepository`，完整实现 `appendEvent / appendEvents(CAS) / getEventVersion / findEvents`；`searchEvents` 走接口 default | `FileSessionRepository.java` L126-211 |
| DTO `PersistedEvent` 有 `eventType / payload` 分支，COMPACTION 边界可落盘重载 | `FileSessionRepository.java` L459-462 |
| 手动压缩 `sessionService.compact(sessionId, req -> true, manualStrategy)`；自动压缩 `sessions.compact(sessionId, trigger, strategy)` | `CodingAgent.java:1532`、`PreflightCompactionAdvisor.java:52` |
| 策略返回官方六参 `CompactionResult(covered, pinned=∅, preserved, summary, saved, strategy)`，注释明写「不再销毁原日志」 | `BoundedSummarizationCompactionStrategy.java:188-192` |
| 「compact 后全日志含 boundary + m1..m6 全部存活；活跃视图 = summary + 后 3 条；重载不丢」已被钉住，14/14 绿 | `FileSessionRepositoryTest.compactedSessionSurvivesSanitizeAndReopen` |
| `replaceEvents` 7 个调用点全在**全日志**上做手术（裁尾/删孤儿/外置工具结果/中段插 user），无一处「拿视图覆盖日志」 | `CodingAgent.java` L759/787/945/958/988/1750、`GoalManager.java:1134` |
| 加载即净化 `SessionEvents.sanitize` 透传非 MESSAGE 事件，**有 boundary 时跳过折叠** | `SessionEvents.java` L74-91 |
| `CodingAgent.submit` 的 toolContext 现有 `turnId / sessionId / capabilities` 三键，session id 走的是 advisor 通道 `.advisors(a -> a.param(SESSION_ID_CONTEXT_KEY, sidSnapshot))` | `CodingAgent.java:634-639` |
| `ToolRegistry` 未登记 → UNKNOWN → DEFAULT 档每次调用弹审批；`ToolRegistryCompletenessTest` 对运行时工具集与登记表**双向**比对 | `ToolRegistry.java:11`、`ToolRegistryCompletenessTest` |
| 主 agent 专属工具拼在 `toolsWithTask` 尾部，下标「相对末尾」硬编码（现为 5 个），不进 `decoratedList`（子 agent 拿不到） | `AgentTools.java:682-694` |
| `implementation-map.md` §6.2「经 `replaceEvents` 覆盖写回——压缩是销毁式的」是迁移前描述，现为错误 | `implementation-map.md:468-470` |
| 本机 208 个会话文件 0 个含真实 boundary（198 个为迁移前旧格式）：迁移后尚未触发过压缩 | 本轮 `python3` 扫描 |

## 3. 非目标

- 不改存储层：`FileSessionRepository` / 落盘格式 / 压缩策略**零改动**。
- 不搜索 tool 结果（官方 `EventQuery` 只匹配消息 text；tool 结果数据在 `responses[]`）。
- 不做跨会话召回、不做语义/模糊检索。
- 子 agent 不挂召回工具（它们无会话记忆，`chat_memory_conversation_id` 不在 toolContext，挂了恒返回 unavailable）。
- 不清理旧格式（迁移前销毁式压缩）文件——被压掉的历史不可逆。

## 4. 被淘汰的备选

| 备选 | 淘汰理由 |
|---|---|
| 引入官方 `SessionTurnAdvisor.sessionIdInToolContext(true)` | 它还负责建会话、补未应答 tool_call、存 returnDirect 结果、跑压缩——code-tui 对这四件事各有自建等价物（`SessionIdStreamGuardAdvisor` / `PreflightCompactionAdvisor` / `trimDanglingToolCalls`），引入即双轨冲突。其 `withSessionIdInToolContext` 的实质就是往 toolContext `put(SESSION_ID_CONTEXT_KEY, sid)` 且「调用方已设的值优先」，在 `CodingAgent.submit` 复刻一行是官方认可的等价做法 |
| 自写召回工具（直接调 `sessionService.searchEvents`） | 能搜 tool 结果，但多一份要维护的描述/入参 schema；先用官方工具，搜索面不够再扩展 |
| 让 `SessionMemoryAdvisor` 顺带写 toolContext | 那是改库；且 advisor 写 toolContext 需 `mutate().chatOptions(...)`，与 code-tui 每回合 `perRequestOptions.mutate()` 叠加，时序面变宽 |
| `FileSessionRepository` 重写 `searchEvents` 下推过滤 | 文件已整体在内存，default 内存过滤零额外 IO；过早优化 |

## 5. 设计（三处改动）

1. **`AgentTools.build`**：`ToolCallbacks.from(SessionRecallTools.builder(sessionService).build())` → 经
   `PermissionCallback(ToolEventCallback(...))` 两层装饰（与 TaskOutput / ListTasks 同：返回值纯文本、不包
   `MediaExternalizingCallback`），拼进 `toolsWithTask` 尾部（5 → 6，同步改数组长度与全部既有下标）。仅主 agent。
   `sessionService` 的构造需前移到工具装配之前（现位于 ChatClient 段之前、工具装配之后）。
2. **`ToolRegistry`**：`put("conversation_search", INTERNAL, null, false)`——只读自己的会话日志，无外部副作用。
3. **`CodingAgent.submit`**：`.toolContext(Map.of(...))` 增加 `SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY → sidSnapshot`
   （与 `.advisors(a -> a.param(同一 key, 同一值))` 并列，两处同源同快照）。

## 6. 风险与边界

- **官方工具的局限**：只搜 user/assistant 文本、纯子串匹配、每页 ≤100、最多翻到第 1000 个匹配、返回截断片段。
- **文件只增不减**：append-only 下被覆盖事件永不清理，长会话文件 = 全历史（与官方 JDBC 实现同理，靠 TTL）。
- **下标硬编码**：`toolsWithTask` 尾部下标改错不会编译失败、只会让某工具静默变 null——由 `ToolRegistryCompletenessTest.noStaleEntries`（登记了却运行时没有）与本次新增的主/子 agent 工具集断言兜底。
- **权限**：若漏登记 `ToolRegistry`，`everyBuiltinToolIsRegistered` 直接红；若登记但不挂工具，`noStaleEntries` 直接红。
