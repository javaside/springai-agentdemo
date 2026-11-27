# Session Memory 课程化重构（设计稿）

- 日期：2026-11-28
- 分支：`feature/session-course`
- 状态：用户于 2026-11-28 口头批准方向（「示例太少、没有专门讲 Concepts，现在的例子看不懂；重新整理，让学员从零学会这一节」），
  并授权本人自行裁定全部细节、全程不再提问。
- 决策记录：**课程结构按官方文档页一一对应**、**新增三课（会话基础 / 事件过滤 / 自定义事件）**、
  **现有三课改号并补观察点**、**原示例 6–10 顺延为 9–13**——四项为本人裁定，理由见 §4。

## 1. 意图与动机

2026-11-25 合入的 Session Memory 示例（菜单 3 / 4 / 5）直接从 `ChatClient` + `SessionAdvisors` 讲起：
示例 3 一上来就是 `SessionAdvisors.builder(sessions)`、`EventFilter.active()`、`getEvents(...)`，却从未解释
**会话是什么、事件长什么样、什么是回合、什么是视图、`SessionService` 怎么用**。读者没有这些前置概念，
到示例 4 的「日志 vs 视图」自然看不懂——这正是用户的反馈：「没有专门介绍 Concepts，导致现在的例子我都看不懂」。

官方参考文档的 Session Memory 一节共 9 页，有一个明确的教学顺序：

| 官方页 | 教什么 | 现有示例 |
|---|---|---|
| [Session Memory](https://docs.spring.io/spring-ai/reference/api/session.html) | 总览 + Quick Start | 示例 3 的一部分 |
| [Concepts](https://docs.spring.io/spring-ai/reference/api/session/concepts.html) | **Session / SessionEvent / Turn / Active view / SessionService API** | **缺** |
| [Event Filtering](https://docs.spring.io/spring-ai/reference/api/session/event-filter.html) | `EventFilter`：读日志 / 读视图 / 窗口对齐回合 | 仅 README「延伸」提了 `lastN` |
| [Compaction](https://docs.spring.io/spring-ai/reference/api/session/compaction.html) | 触发器、窗口策略、边界如何记录 | 示例 4 |
| [Recall](https://docs.spring.io/spring-ai/reference/api/session/recall.html) | `searchEvents` 与 `conversation_search` | 示例 5（只讲了工具，没讲代码直调） |
| [System Messages](https://docs.spring.io/spring-ai/reference/api/session/system-messages.html) | 系统提示词是配置、不进会话 | **缺** |
| [ChatClient Integration](https://docs.spring.io/spring-ai/reference/api/session/chat-client.html) | 两个 advisor 各做什么 | 示例 3 的一部分 |
| [JDBC Repository](https://docs.spring.io/spring-ai/reference/api/session/jdbc.html) | 落库 | boot-demo 示例 4（不动） |
| [Extension Points](https://docs.spring.io/spring-ai/reference/api/session/extending.html) | 自定义事件类型、状态即最新事件 | **缺** |

本设计把第②步的会话部分重排成一门**从零开始、顺序不可跳**的小课程：先不碰模型，用 `SessionService`
手工建会话、追加事件、读日志（Concepts）；再学怎么读（Event Filtering）；然后才接 `ChatClient`，
看 advisor 替我们做了第 3 课手写的那些事（ChatClient Integration）；之后是压缩、召回；
最后用自定义事件收尾（Extension Points 的前两节）。

## 2. 已核实的事实依据

### 2.1 官方文档（2026-11-28 `curl` 实测）

`reference/api/session.html` 及 8 个子页（`concepts` / `event-filter` / `compaction` / `recall` / `system-messages` /
`chat-client` / `jdbc` / `extending`）全部 200；旧的 `reference/2.1-SNAPSHOT/memory/session/*.html` 也仍然 200。
README 的外链一律改用**稳定版路径** `api/session/...`（2026-11-25 设计时稳定版路径 404，现已可用）。

Concepts 页的四句话是整门课的骨架：*"the session, its events, the turns they form, and the view of the log the
model sees"*；其代码示例**不用 ChatClient、不调模型**，只用 `SessionService`：`create → appendMessage →
getActiveMessages → getEvents(id, EventFilter.all()) → compact → delete`。本课程第 3 课照此口径。

### 2.2 API（本机 `spring-ai-session-2.1.0-sources.jar`，`unzip` 到 `/tmp/sai-src` 核对）

- `SessionService`：`create(CreateSessionRequest)`（id 已存在抛 `SessionAlreadyExistsException`）、
  `findOrCreate(CreateSessionRequest)`（**必须带 id**）、`findById`、`findByMetadata(name, value)`、`delete`、
  `deleteExpiredSessions(Instant)`、`appendEvent(SessionEvent)`、`appendMessage(id, Message)`、
  `appendEvents(id, events, expectedVersion)`（版本不符返回 `false`，成功只推进一次版本）、`getEventVersion`、
  `getEvents(id, filter)`、`getEvents(id)`、`getMessages`、`getActiveMessages`、`searchEvents(id, EventQuery)`、`compact`。
- `DefaultSessionService.Builder`：`sessionRepository(..)`、`allowSystemMessages(boolean)`（默认 false）、
  `defaultTimeToLive(Duration)`（默认 60 天）。`appendEvent` 先过 `checkSystemMessage`：不允许存系统消息时，
  带 `SystemMessage` 的事件抛 `IllegalArgumentException`，消息以 `Storing a SystemMessage in session` 开头。
- `InMemorySessionRepository.appendEvent`：会话不存在抛 `IllegalArgumentException("Session not found: …")`——
  **必须先 `create` / `findOrCreate`**；同一 id 重放是 no-op。
- `Session`：`id()` / `createdAt()` / `expiresAt()` / `metadata()`；`SessionAttributes.PRINCIPAL_NAME`（`"principalName"`）、
  `principalName(session)`。会话没有 owner 字段，归属是 metadata。
- `SessionEvent`：`getId` / `getSessionId` / `getTimestamp` / `getType` / `hasMessage` / `getMessage` / `getPayload` /
  `getMetadata` / `getMessageType` / `isSynthetic` / `isTurnStart`（`MESSAGE` 且 `USER`）/ `hasToolCalls`；
  `Builder`：`id` / `sessionId` / `timestamp` / `type` / `message` / `payload(Map | k,v)` / `metadata`。
- `EventType.of(name)`：必须匹配 `[A-Z][A-Z0-9_.]*`、≤ 64 字符；常量只有 `MESSAGE` 与 `COMPACTION`；
  `canCarryMessage()` 只有 `MESSAGE` 为真。
- `EventFilter`（record）：`all()`、`active()`（= `activeView(true)` + `eventTypes(MESSAGE)`）、`lastN(n)`、
  `builder()`（`eventTypes` / `messageTypes` / `excludeSynthetic` / `activeView` / `window` / `lastN`）、`toBuilder()`、
  `merge()`、`apply()`。`applyWindow`：`Window.Last` 的首条不是回合起点时向前扩到最近的 `isTurnStart()`；
  匹配数 ≤ n 时原样返回。
- `CompactionBoundary` 的 payload 键：`pinnedEventIds` / `summaryEventIds` / `preservedEventIds` /
  `coveredEventCount` / `tokensEstimatedSaved` / `strategy`；`CompactionBoundary.from(SessionEvent)` 还原边界。

### 2.3 现有示例的缺口（读 `SessionMemoryDemo` / `SessionCompactionDemo` / `SessionRecallDemo` 得出）

- 示例 3（`SessionMemoryDemo`）只演示「两轮对话、日志 4 条」，`Session` 对象本身（id / 过期 / metadata）、
  `SessionService` 的直接用法、回合与视图的定义都没有出现。
- `EventFilter.active()` / `all()` 在三个示例里反复使用，但没有任何一处解释两者区别；`lastN` 只在 README 延伸里。
- 示例 4 的边界那一行只说「只追加这一条」，没有展示边界**点名了哪些事件**（官方：「视图按 id 点名，不按位置」）；
  终审 Minor：边界行标 `✗`，与图例「已被压缩覆盖」矛盾，未修。
- 示例 5 只演示模型调 `conversation_search`，没有演示代码直接 `searchEvents`（官方 Recall 页第一节）。
- `describeEvent` 放在 `SessionMemoryDemo` 里，第 3 课（排在它前面）也要渲染日志，应下沉到 `SessionDemoSupport`。

## 3. 目标 / 非目标 / 反目标

**目标**

1. 新增三课，与官方页一一对应：第 3 课会话基础（Concepts）、第 4 课事件过滤（Event Filtering）、
   第 8 课自定义事件（Extension Points 前两节）。**三课都不调模型、不需要 API key。**
2. 现有三课改号并各补一个观察点：第 5 课会话记忆（ChatClient Integration：补「系统提示词不进会话」）、
   第 6 课会话压缩（补「边界按 id 点名」；修边界行标记）、第 7 课会话召回（补「代码直接 `searchEvents`」）。
3. 菜单重排为 1–13，`AgentDemoApplicationTest` 钉住新顺序与弃用标注。
4. agent-demo README 的会话部分改为「课程」结构（课程总表 + 每课「是什么 / 为什么存在 / 什么时候用 + 代码 + 真实输出 +
   实现要点」）；根 README 第②步表、`AGENTS.md` 模块表同步；外链改稳定版路径。
5. 每课的可测逻辑用不需要 key 的单测钉住，先红后绿。

**非目标**

- 不改 `springai-boot-demo`（JDBC 落库已覆盖官方 JDBC 页）、不改 `springai-code-tui`、不动版本号 / CHANGELOG /
  release notes。
- 不讲 Extension Points 的后三节（advisor 包在会话 advisor 外面、装饰 `SessionService`、自定义仓库）与
  JDBC 页的「实现一个仓库」——README 指向官方页。
- 不迁移、不删除旧的 `ChatMemory` 示例（2026-11-25 用户已定）。
- 不开 `-parameters`（留给用户）。

**反目标（做了即失败）**

- 第 3 / 4 课里出现 `ChatClient` / `SessionAdvisors`——Concepts 与 Event Filtering 两页的核心就是「不依赖 ChatClient」。
- 某课用到还没教过的 API（违反「示例只用已教 API」）：第 5 课才能出现 `SessionAdvisors`，第 6 课才能出现
  `compact` / `TurnCountTrigger`，第 7 课才能出现 `SessionRecallTools`，第 8 课才能出现 `EventType.of` / `appendEvents`。
- README 里的「真实输出」没跑过就写——三课新示例的输出必须真机跑出来（它们不需要 key，没有借口）。
- 用比喻替代定义：回合、视图、事件都要先用 Java 的话说清（见 §5），比喻只能跟在定义后面。

## 4. 方案取舍

**课程结构按官方页一一对应**（本人裁定）。被淘汰：
- 按现有三课各自「加一段概念解释」——概念散在三个示例里，没有先后关系，第 4 课压缩仍然要回头解释视图；
- 把 Concepts 写成 README 一节、不加示例——用户明确说「示例太少」，且回合 / 视图这种结构性概念，看一段打印出来的
  日志比读三段文字快。

**新增三课都不调模型**（本人裁定）：Concepts 页的官方示例本身就是 `appendMessage` 手工追加；不调模型则
① 学习成本为零（不需要 key）、② 输出确定（测试可以断言精确文本）、③ 把「会话只是个日志」这件事与「模型怎么回答」
彻底解耦。被淘汰：第 3 课末尾加一轮真机对话「看看 advisor 也做同样的事」——那是第 5 课的内容。

**事件过滤单独成课而不是并入第 3 课**（本人裁定）：官方单列一页；`all()` / `active()` / `lastN` 三个读法在后面三课里
到处出现，先集中教一次，后面只需引用。被淘汰：并入压缩课——过滤与压缩是两件事（读 vs 写），放一起会让
「日志 vs 视图」和「窗口 vs 压缩」两组概念互相干扰。

**自定义事件作为第 8 课（进阶）**（本人裁定）：它回答「事件日志除了存消息还能干什么」，是 Extension Points 页前两节
（自定义类型、状态即最新事件）的最小演示，也是 code-tui 那种「把运行状态记进日志」的做法的雏形。放最后，
学不完可以跳过，不影响前七课。只演示 `appendEvents` 带版本号追加的「两个写者只成一个」，不展开事务与重试策略。

**System Messages 不单独成课**（本人裁定）：内容只有一条规则（系统提示词是配置，不进会话；默认拒绝存）。放在第 5 课
（`ChatClient` 的 `defaultSystem` 就在那里）用一行输出点明，README 延伸给被拒绝 / 开启后的两段代码，单测钉住。

**三课新示例的构造器不接收 `ChatClient`**（本人裁定）：`new SessionBasicsDemo()` 这种无参构造本身就是信号——本课不需要模型。
`AgentDemoApplication.demos(..)` 里对应三行不传 `chatClient`。

**现有三课的内容增强各一个提交，改号与注册另起一个提交**：改号是机械改动（`order()` / 类注释 / 交叉引用 /
`AgentDemoApplicationTest` 的期望列表），与内容增强分开才可审。为避免中间提交里菜单编号冲突，三课新示例先以最终的
`order()` 与「示例 N」注释落地但**暂不注册进 `demos()`**，改号提交一次完成注册与顺延。

**原示例 6–10 顺延为 9–13**：2026-11-25 已顺延过一次（3–7 → 6–10），本次再顺延。代价是根 README 与 agent-demo README
里的编号引用要再对一遍；用 `grep '示例 ?[0-9]+'` 全仓复核（`docs/superpowers/` 下的历史文档按当时编号书写，不改）。

## 5. 课程设计

通用约定（沿 2026-11-25 的口径）：每个示例把「跑对话 / 读日志与视图」抽成 `static` 包内方法并返回 `record`，
`run()` 只负责打印；可测逻辑由脚本化模型或纯 `SessionService` 的单测钉住；输出里每条事件一行（`describeEvent`），
事件行折叠空白并截到 60 字。

**定义的口径**（先用 Java 的话说，再给比喻；术语首现附官方英文）：

- **会话（Session）**：一次连续对话的身份——一个不可变值，只有 `id` / `createdAt` / `expiresAt` / `metadata`；
  **不带消息**。事件存在仓库里，通过 `SessionService` 读写。
- **事件（SessionEvent）**：日志的一行。`MESSAGE` 事件包一条 Spring AI `Message`（user / assistant / tool），多出
  `id` / `sessionId` / `timestamp` / `type`；其它类型的事件用 `payload` 记运行状态。事件追加后不可改。
- **日志（log）**：一个会话的全部事件，按追加顺序排列，只增不减。
- **回合（turn）**：一条用户消息 + 到下一条用户消息之前的全部内容（助手回复、工具调用、工具结果）。
  `SessionEvent.isTurnStart()` 为真的事件开一个回合。
- **视图（view）**：日志里**发给模型的那部分**。没有压缩时视图 = 日志；压缩后由最新的 `COMPACTION` 边界按 id 点名。
- **压缩（compaction）**：往日志追加一条边界，让旧回合离开视图；不删、不改任何事件。

### 5.1 第 3 课 `SessionBasicsDemo`：会话基础——会话、事件、回合、视图（Concepts）

- 标题：`会话基础：会话、事件、回合、视图`；`order()` = 3；无参构造。
- 认知：**会话 = 一份只追加的事件日志；回合 = 一条用户消息到下一条用户消息之前；视图 = 发给模型的那部分
  （没压缩时就是整份日志）。**
- 做法（全部只用 `SessionService`）：
  1. `sessions.create(CreateSessionRequest.builder().id("demo-basics").metadata(PRINCIPAL_NAME, "alice").build())`，
     打印会话头（id / 创建时间 / 过期时间 / metadata），点明「会话本身不带消息」。
  2. 手工追加 3 个回合共 8 条事件：回合 1 纯问答（2 条）、回合 2 带一次工具调用
     （user → assistant(toolCalls) → tool → assistant，4 条）、回合 3 纯问答（2 条）。助手请求调用用
     `AssistantMessage.builder().toolCalls(..)`，工具结果用 `ToolResponseMessage.builder()..`。
  3. 打印整份日志，回合起点标 `▶`；按 `isTurnStart()` 切成 3 个回合并打印各回合的事件序号范围。
  4. `getActiveMessages()` 与 `getEvents(id, EventFilter.active())`：没有压缩，视图就是整份日志（8 条）。
  5. 归属：再建一个 `principalName=bob` 的会话，`findByMetadata(PRINCIPAL_NAME, "alice")` 只返回 alice 的那个。
  6. 注意：试 `appendMessage(id, new SystemMessage("…"))` → 抛 `IllegalArgumentException`，打印异常消息的第一句：
     系统提示词是配置，每次请求从代码给，不存进会话（第 5 课会看到 `ChatClient` 的 `defaultSystem` 确实不在日志里）。
- 输出形态（措辞留给实施，以下信息必须出现）：

  ```
  会话 demo-basics：创建于 10:12:33，过期于 2027-01-27T10:12:33Z（服务默认 60 天），metadata={principalName=alice}
  会话本身不带消息：事件存在仓库里，通过 SessionService 读。

  事件日志（8 条，只追加）——▶ 标记回合起点：
    ▶ #1  user       …  Spring AI 的 Session 是什么？
      #2  assistant  …  它是一份只追加的事件日志。
    ▶ #3  user       …  那它和 ChatMemory 有什么区别？
      #4  assistant  …  🔧 searchDocs({"query":"ChatMemory vs Session"})
      #5  tool       …  ChatMemory 是消息列表；Session 是事件日志……
      #6  assistant  …  区别在于：事件带 id / 时间 / 类型，只会追加。
    ▶ #7  user       …  举个例子？
      #8  assistant  …  比如压缩：只追加一条边界，不改写日志（示例 6）。

  回合（turn）：一条用户消息 + 到下一条用户消息之前的全部内容。上面 8 条 = 3 个回合：
    回合 1：#1–#2（2 条，纯问答）
    回合 2：#3–#6（4 条，含一次工具调用：请求 → 结果 → 最终回答）
    回合 3：#7–#8（2 条）

  视图（view）：日志里发给模型的那部分。没有压缩时视图 = 整份日志：getActiveMessages() 返回 8 条消息。

  会话属于谁：会话没有 owner 字段，归属是 metadata 里的 principalName。
    findByMetadata(principalName, "alice") → [demo-basics]；findByMetadata(principalName, "bob") → [demo-basics-bob]

  试一试：往会话里存一条 SystemMessage → IllegalArgumentException：Storing a SystemMessage in session … is disabled.
    系统提示词是配置不是对话：每次请求从代码给（ChatClient 的 defaultSystem / .system），不进会话（详见第 5 课）。
  ```

- 可测的纯逻辑：`static BasicsRun play(SessionService sessions)`（建两个会话、追加 8 条、读视图、切回合、
  试存系统消息并捕获异常类型与消息）、`static List<List<SessionEvent>> splitTurns(List<SessionEvent> log)`、
  `static List<String> renderLog(List<SessionEvent> log, ZoneId zone)`、`static String describeSession(Session, ZoneId)`。

### 5.2 第 4 课 `SessionEventFilterDemo`：事件过滤——读日志、读视图、开窗口（Event Filtering）

- 标题：`事件过滤：读日志、读视图、开窗口`；`order()` = 4；无参构造。
- 认知：**`EventFilter` 只决定「读回来什么」，从不改变日志；`lastN(n)` 的 n 是下限不是上限——窗口永远向前扩到回合起点。**
- 做法：沿用第 3 课的那段对话（调用 `SessionBasicsDemo.play(sessions)`，换一个会话 id），只用三种读法：
  1. `EventFilter.all()` 8 条 vs `EventFilter.active()` 8 条：没压缩时相同；点明 `active()` = `activeView(true)` +
     `eventTypes(MESSAGE)`，压缩后两者才会分开（第 6 课）。
  2. 窗口：`lastN(4)` / `lastN(3)` / `lastN(2)` / `lastN(1)`，打印各自的条数与在日志里的序号——
     `lastN(4)` 与 `lastN(3)` 都回到 #3（回合 2 的起点），`lastN(2)` 与 `lastN(1)` 都是 #7–#8。
  3. 按类型筛：`messageTypes(Set.of(USER))` → 3 条；再读 `all()` 仍是 8 条——被排除的事件一直在日志里。
- 输出形态：

  ```
  沿用示例 3 的那段对话（3 个回合、8 条事件，回合 2 含一次工具调用）。

  ① 读整份日志 vs 读视图
    EventFilter.all()      → 8 条    日志里的一切，包括将来会被压缩覆盖的事件与压缩边界
    EventFilter.active()   → 8 条    视图：发给模型的那部分。没压缩时与日志相同；示例 6 压缩后两者才分开

  ② 开窗口：lastN(n) 取最近 n 条——n 是下限，不是上限
    lastN(4)  → 6 条：#3 #4 #5 #6 #7 #8    窗口落在回合 2 中间，向前扩到回合起点 #3
    lastN(3)  → 6 条：#3 #4 #5 #6 #7 #8    同上
    lastN(2)  → 2 条：#7 #8                正好是一个回合
    lastN(1)  → 2 条：#7 #8                只想要回答 #8 不行：模型不能看到没有提问的回答
  窗口永远对齐回合起点（isTurnStart）：模型不会拿到「没有工具调用的工具结果」，也不会拿到「没有提问的回答」。

  ③ 按类型筛
    messageTypes(USER)   → 3 条：#1 #3 #7
    eventTypes(MESSAGE)  → 8 条（EventFilter.active() 就是 activeView(true) + eventTypes(MESSAGE)）
    再读 all()           → 8 条：被筛掉的事件一直在日志里，过滤只影响这一次读的结果
  ```

- 可测的纯逻辑：`static FilterRun read(SessionService sessions, String sessionId)`（七种读法的结果）、
  `static String describeWindow(List<SessionEvent> log, List<SessionEvent> window)`（`6 条：#3 #4 …`，序号按 id 在日志里定位）。

### 5.3 第 5 课 `SessionMemoryDemo`：会话记忆——接入 ChatClient（ChatClient Integration）

- `order()` 3 → 5；标题改为 `会话记忆：接入 ChatClient（SessionAdvisors）`；类注释重写：开头点明「第 3 课手写的
  `appendMessage` / 读视图，这里由两个 advisor 代劳」，再讲 `SessionTurnAdvisor`（包住整个回合）与 `SessionMemoryAdvisor`
  （每一轮模型调用）各做什么。
- 运行代码不变（两轮对话、第 2 轮前读活跃视图、结束后打印日志），`describeEvent` 下沉到 `SessionDemoSupport`。
- 补一个观察点（只加输出）：打印日志后加一行「`ChatClient` 配了 `defaultSystem`，但日志里没有 system 事件：
  系统提示词是配置，每次请求从代码给，不进会话」。
- README 本课新增「两个 advisor 各做什么」小表（记忆 advisor 每次模型调用：找 / 建会话 → 读视图 → 拼 prompt → 存用户消息或
  工具结果 → 存回复；回合 advisor 每次 `ChatClient` 调用：建会话、补上一回合遗留的工具结果、回合结束后压缩）。

### 5.4 第 6 课 `SessionCompactionDemo`：会话压缩——日志与视图（Compaction）

- `order()` 4 → 6；类注释补「边界按 id 点名」；「见示例 5」→「见示例 7」。
- 边界那一行改为显示边界 payload 的内容：从 `CompactionBoundary.from(event)` 读 `preservedEventIds` 映射回日志序号、
  `coveredEventCount`，例如 `← 压缩边界：点名保留 #5 #6 #7 #8，覆盖 4 条；只追加这一条，上面任何一条都没被改写`。
- 边界行的标记由 `✗` 改为 `⊥`（官方 Compaction 页的记法），图例改为「✓ 还在视图里，✗ 已被压缩覆盖，⊥ 压缩边界
  （本身不属于视图）」——修掉 2026-11-25 终审的 Minor。

### 5.5 第 7 课 `SessionRecallDemo`：会话召回——找回被压缩的内容（Recall）

- `order()` 5 → 7；「示例 4」→「示例 6」。
- 补一幕（只用 `SessionService`）：第 4 轮压缩后、第 5 轮提问前，代码直接 `sessions.searchEvents(sessionId,
  EventQuery.keyword("海棠"))`，打印命中的条数与事件行——**召回首先是 `SessionService` 的读 API，`conversation_search`
  工具只是把它交给模型**。`RecallRun` 增加 `codeHits`。

### 5.6 第 8 课 `SessionCustomEventDemo`：自定义事件（进阶）——把运行状态记进日志（Extension Points）

- 标题：`自定义事件（进阶）：把运行状态记进日志`；`order()` = 8；无参构造。
- 认知：**事件类型就是一个名字（`EventType.of`），数据放 `payload`；自定义事件永远不进视图；「状态」不改旧事件，
  是某类型最新的一条事件；带版本号的 `appendEvents` 让两个写者只成一个。**
- 做法：
  1. `static final EventType PROGRESS = EventType.of("DEMO.PROGRESS")`、`CLAIM = EventType.of("DEMO.CLAIM")`。
  2. 建 `principalName=alice` 的会话；追加 2 个回合的对话，中间穿插 3 条 `PROGRESS` 事件（`payload("step", …).payload("percent", …)`）。
  3. 打印整份日志（10 条，自定义事件行显示类型与 payload）；`active()` 只有 8 条 `MESSAGE`——自定义事件不进 prompt、
     不参与压缩；`eventTypes(Set.of(PROGRESS))` 从整份日志读回 3 条。
  4. 状态 = 最新一条：`eventTypes(PROGRESS).lastN(1)` → 第 3 条 `PROGRESS`（`step=write, percent=80`）。点明日志只追加。
  5. 两个写者同时认领：`v = getEventVersion`；`tryClaim(sessions, id, "worker-A", v)` → `true`；
     `tryClaim(sessions, id, "worker-B", v)`（同一个 v）→ `false`。再读 `eventTypes(CLAIM)` 只有 A 的一条。
- 输出形态：

  ```
  第一幕：自定义事件类型——EventType.of("DEMO.PROGRESS")，数据放 payload
    日志（10 条）：
      ▶ #1  user …  /  #2  assistant …  /  #3  DEMO.PROGRESS  {percent=20, step=research}  …
    active() 视图只有 8 条 MESSAGE：自定义事件不进 prompt、不参与压缩。
    eventTypes(DEMO.PROGRESS) → 3 条：#3 #6 #9（从整份日志里读，不要从视图里读）

  第二幕：状态 = 某类型最新的一条事件
    newest(DEMO.PROGRESS) → #9 {percent=80, step=write}
    日志只追加：要「改」状态，就再追加一条。

  第三幕：带版本号的追加——两个写者同时认领，只有一个成功
    两个写者都读到版本 v=13
    worker-A appendEvents(claim, 13) → true
    worker-B appendEvents(claim, 13) → false   日志已经变了：重新读、重新决定
    eventTypes(DEMO.CLAIM) → 1 条：owner=worker-A
  ```

- 可测的纯逻辑：`static CustomEventRun play(SessionService sessions)`、`static boolean tryClaim(SessionService, String sessionId,
  String owner, long expectedVersion)`、`static String describePayload(SessionEvent event)`（键排序）。

## 6. 菜单总表（新序）

| 序 | 示例类 | 标题 | 官方页 | 调模型 |
|---|---|---|---|---|
| 1 | `ToolCallingDemo` | 不变 | — | 是 |
| 2 | `ChatMemoryDemo` | 对话记忆（ChatMemory，2.1 起已弃用）（不变） | — | 是 |
| 3 | `SessionBasicsDemo` **新** | 会话基础：会话、事件、回合、视图 | Concepts | 否 |
| 4 | `SessionEventFilterDemo` **新** | 事件过滤：读日志、读视图、开窗口 | Event Filtering | 否 |
| 5 | `SessionMemoryDemo` | 会话记忆：接入 ChatClient（SessionAdvisors） | ChatClient Integration | 是 |
| 6 | `SessionCompactionDemo` | 会话压缩：日志与视图 | Compaction | 是 |
| 7 | `SessionRecallDemo` | 会话召回：找回被压缩的内容 | Recall | 是 |
| 8 | `SessionCustomEventDemo` **新** | 自定义事件（进阶）：把运行状态记进日志 | Extension Points | 否 |
| 9 | `MultiStepAgentDemo` | 不变 | — | 是 |
| 10 | `ToolMemoryAdvisorDemo` | Advisor 顺序（ChatMemory，2.1 起已弃用）（不变） | — | 是 |
| 11 | `ToolSearchDemo` | 不变 | — | 是 |
| 12 | `SkillToolDemo` | 不变 | — | 是 |
| 13 | `TodoWriteToolDemo` | 不变 | — | 是 |

`ChatMemoryDemo` 类注释里的「见示例 3」改为「第 3–7 课」；`ToolMemoryAdvisorDemo` 的「见示例 4」→「见示例 6」；
`SessionRecallDemo` 注释里的「同示例 8、9」→「同示例 11、12」。

## 7. 测试策略

三课新示例与三处增强都先写测试、看到红、再实现；全部不需要 API key。条数与 id 都断言具体值。

| 测试类 | 用例 | 钉住的行为 |
|---|---|---|
| `SessionBasicsDemoTest` | `threeTurnsAppendEightEventsAndSplitIntoTurnsOfTwoFourTwo` | 日志 8 条，类型序列 `U A U A T A U A`；`splitTurns` 得 2 / 4 / 2；#4 `hasToolCalls`；视图 id 与日志相同；`getActiveMessages` 8 条 |
| | `sessionCarriesIdentityAndOwnerNotMessages` | `id` 为请求的 id；`expiresAt` 非空（服务默认 60 天）；`principalName` = alice；`findByMetadata(PRINCIPAL_NAME, "alice")` 只含本会话、`"bob"` 只含另一个 |
| | `creatingTheSameIdTwiceFailsAndLeavesTheSessionAlone` | 第二次 `create` 抛 `SessionAlreadyExistsException`；`findById` 仍是第一个（`createdAt` 相同）；`findOrCreate` 返回已存在的 |
| | `systemMessageIsRejectedByDefaultAndAcceptedWhenAllowed` | 默认 `appendMessage(SystemMessage)` 抛 `IllegalArgumentException` 且消息以 `Storing a SystemMessage` 开头（断言不含默认 `Assert` 文案）；`allowSystemMessages(true)` 的服务接受并能在日志里读到 |
| | `renderLogMarksTurnStartsAndKeepsOneEventPerLine` | 行前缀 `▶ #1` / `  #2`…；工具调用行含 `🔧 searchDocs(`；工具结果行含数据 |
| `SessionEventFilterDemoTest` | `windowsAreLowerBoundsExtendedToTheTurnStart` | `all` / `active` 各 8；`lastN(4)` 与 `lastN(3)` 的 id 都等于日志第 3–8 条；`lastN(2)` 与 `lastN(1)` 都等于第 7–8 条 |
| | `typeFiltersChangeOnlyWhatAReadReturns` | `messageTypes(USER)` 3 条全为 USER；`eventTypes(MESSAGE)` 8 条；之后再读 `all()` 仍 8 条 |
| | `describeWindowNamesPositionsInTheLog` | 精确字符串 `6 条：#3 #4 #5 #6 #7 #8` |
| `SessionCustomEventDemoTest` | `customEventsStayInTheLogButNeverEnterTheView` | 日志 10 条；`active()` 8 条且全为 MESSAGE；`eventTypes(PROGRESS)` 3 条；`newest` 的 payload `step=write` |
| | `versionCheckedAppendLetsOnlyOneWriterWin` | 同一版本两次 `tryClaim`：先 `true` 后 `false`；`eventTypes(CLAIM)` 恰 1 条且 owner 为先到者；`getEventVersion` 只推进 1 |
| | `describePayloadSortsKeys` | `{percent=20, step=research}` |
| `SessionMemoryDemoTest`（改） | 现有三例改为调用 `SessionDemoSupport.describeEvent`；新增 `systemPromptIsNeverStoredInTheLog`：共享 `ChatClient`（带 `defaultSystem`）两轮后日志里没有 SYSTEM 类型；`promptSizes` 不变 |
| `SessionCompactionDemoTest`（改） | `renderLogMarksWhichEventsAreStillInTheView`：边界行前缀改 `⊥`；新增断言：边界行含 `点名保留 #5 #6 #7 #8` 与 `覆盖 4 条` |
| `SessionRecallDemoTest`（改） | `recallFindsEventsOutsideTheView` 增加 `run.codeHits()` 两条且首条为 USER 含「海棠」 |
| `AgentDemoApplicationTest`（改） | 期望 `1..13` 与新的类名列表；弃用标题下标 1 与 9；新增 `lessonsWithoutModelNeedNoChatClient`：第 3 / 4 / 8 课用无参构造也能 `run()` |

变异测试按 `CONTRIBUTING.md`：每个新用例至少一次「改坏实现 → 变红 → 改回」。计划里逐条列出变异点。

## 8. 文档同步清单

| 文件 | 改动 |
|---|---|
| `springai-agent-demo/README.md` | 示例清单表改为 13 行；新增「会话（Session）课程：示例 3–8」总表（课 / 官方页 / 核心认知 / 要不要 key）；新增第 3 / 4 / 8 课详解；第 5 / 6 / 7 课详解改号并补新观察点的输出与讲解（advisor 分工表、边界点名、代码直调搜索）；「延伸」里 `lastN` 一段并入第 4 课，新增「系统提示词为什么被拒绝」一段；原示例 7 / 8 / 9 / 10 详解改为 10 / 11 / 12 / 13，正文交叉引用同步；外链改 `api/session/...` |
| `README.md`（根） | 第②步「核心」表改为 1–10（3 会话基础 / 4 事件过滤 / 5 会话记忆 / 6 压缩 / 7 召回 / 8 自定义事件 / 9 多步 Agent / 10 Advisor 顺序），「进阶」表改为 11–13；「建议先跑一遍示例 6」改为示例 9；注明示例 3 / 4 / 8 不需要 key；第⑥步桥接表的「对话记忆 / 会话记忆」一行不变 |
| `AGENTS.md` | 模块表 `springai-agent-demo` 一行：「会话记忆（Session Memory）」改为「会话课程（基础 / 过滤 / 记忆 / 压缩 / 召回 / 自定义事件）」 |
| `springai-boot-demo/README.md` | 不改（其「示例 4」是本模块菜单号；对手动接线的描述仍成立） |
| 本设计稿 | 实施记录回填（真机输出、与设计出入、TDD / 变异证据） |

`CHANGELOG.md`、release notes、版本号不动。

## 9. 风险与实施时必须确认的事项

1. **第 3 课手工构造带工具调用的回合**：`AssistantMessage.builder().toolCalls(List.of(new ToolCall(id, "function", name, args)))`
   与 `ToolResponseMessage.builder().responses(List.of(new ToolResponse(id, name, data)))` 的构造方式以 2.1.0 的
   `spring-ai-model` 为准（测试桩 `ScriptedChatModel.toolCall` 已在用同一套 builder）；写之前先用一段取证代码跑通，
   不凭记忆写。
2. **`findByMetadata` 在内存仓库上的行为**：`InMemorySessionRepository` 对 `PRINCIPAL_NAME` 的索引是「每个仓库都索引」
   的契约；实施第一步先实测两个会话的返回结果，再写断言。
3. **真机输出**：三课新示例不需要 key，必须真机跑出来贴 README；第 5 / 6 / 7 课改动的输出需要 `DEEPSEEK_API_KEY`
   （已在环境里，不打印、不落盘）。第 6 课边界行与第 7 课代码搜索是新输出，要真机确认格式。
4. **改号触点**：§6 末尾列出；改完 `grep -rn '示例 ?[0-9]\+' springai-agent-demo README.md AGENTS.md` 复核。
5. **JDK 版本**：本机 JDK 21；CI 的 JDK 17 一侧此前未验证过 agent-demo 测试，本次仍无法本地验证，合并后由 CI 裁定。

## 10. 留给实施者的决定

无——用户授权本人全程裁定。输出措辞、对齐宽度跟现有示例风格；提交粒度见 §4 末段与计划。

## 附录 A 官方页 → 课程映射（便于日后对账）

| 官方页 | 课 | 覆盖的官方小节 | 未覆盖 |
|---|---|---|---|
| Concepts | 3 | Session、SessionEvent、Event types、Message types、Turn、The active view、SessionService（建 / 追加 / 读 / 找）| Idempotent appends、Optimistic concurrency（第 8 课演示其用法）、Ordering |
| Event Filtering | 4 | Shortcuts、Builder、Windows keep turns whole、What is stored（读侧） | Merging filters（README 一句话） |
| Compaction | 6 | Entry point、Triggers、The window strategy、How a pass is recorded | Summarizer（README 延伸已有）、Tricky cases |
| Recall | 7 | Searching a session、The `conversation_search` tool、Giving the tool the session id | 分页与 `maxTextLength` |
| System Messages | 5（一行）+ README 延伸 | Conversation or configuration、What the library does | 存系统消息的权衡 |
| ChatClient Integration | 5 | What the advisors do、Setup、Context keys（会话 id 一个） | Tool-call integrity、Streaming |
| JDBC Repository | boot-demo 示例 4 | — | — |
| Extension Points | 8 | Your own event types、State as the newest event | Advisors around、Decorating、A store of your own |

## 附录 B 取证程序与实测输出

程序：[`dev/session-memory-evidence/SessionCourseEvidence.java`](../../../dev/session-memory-evidence/SessionCourseEvidence.java)，
不属于任何模块的构建，复跑命令写在类注释里；只用 `SessionService`，不联网、不需要 key。2026-11-28 实测（节选）：

```
session.id=alice-1 createdAt=2026-11-27T17:15:49.933091Z expiresAt=2027-01-26T17:15:49.933091Z metadata={principalName=alice}
日志条数=8 类型序列=[USER, ASSISTANT, USER, ASSISTANT, TOOL, ASSISTANT, USER, ASSISTANT]
#4 hasToolCalls=true type=MESSAGE isTurnStart=false
#5 getText=                       （ToolResponseMessage.getText() 是空串，内容在 getResponses() 里）
isTurnStart 序列=[▶, ·, ▶, ·, ·, ·, ▶, ·]
getActiveMessages 条数=8 视图 id 与日志相同=true
第二次 create → SessionAlreadyExistsException: Session already exists: alice-1
findOrCreate(alice-1).createdAt 与原会话相同=true principalName 仍为=alice
findByMetadata(alice)=[alice-1] findByMetadata(bob)=[bob-1] findByMetadata(nobody)=0
bob.expiresAt 距 createdAt 的天数=60
all()=8 active()=8
lastN(4) → 6 条：[3, 4, 5, 6, 7, 8]
lastN(3) → 6 条：[3, 4, 5, 6, 7, 8]
lastN(2) → 2 条：[7, 8]
lastN(1) → 2 条：[7, 8]
messageTypes(USER)=3 条：[1, 3, 7]
eventTypes(MESSAGE)=8 再读 all()=8
merge: lastN(4).merge(active()) → window=Last[n=4] activeView=true eventTypes=[MESSAGE]
compact(TurnCountTrigger(1), lastTurns(1))：isUnchanged=false covered=6 preserved=2 pinned=0
boundary.preservedEventIds 位置=[7, 8] coveredEventCount=6 tokensEstimatedSaved=105 strategy=window
边界 payload 原始键=[strategy, coveredEventCount, preservedEventIds, tokensEstimatedSaved, summaryEventIds, pinnedEventIds]
compact 后 active()=[7, 8]
PROGRESS 条数=1 type=DEMO.PROGRESS hasMessage=false isTurnStart=false payload={percent=20, step=research} percent 的类型=Integer
active() 条数=2（3 条日志里只有 2 条 MESSAGE）
version=3 / A appendEvents(v)=true / B appendEvents(同 v)=false / version 之后=4 / CLAIM 条数=1 owner=worker-A
EventType.of("demo.progress") → IllegalArgumentException: Event type name 'demo.progress' must match [A-Z][A-Z0-9_.]*
appendMessage(SystemMessage) → IllegalArgumentException: Storing a SystemMessage in session 'carol-1' is disabled. System prompts are configuration: ...
allowSystemMessages(true)：日志 2 条，类型=[SYSTEM, SYSTEM]
appendMessage(不存在的会话) → IllegalArgumentException: Session not found: no-such-session
```

两条设计稿据此修正的事实：① `ToolResponseMessage.getText()` 是空串，渲染工具结果必须读 `getResponses()`（现有
`describeEvent` 已如此）；② `CompactionBoundary` 的 record 访问器是 `coveredEventCount()` / `tokensEstimatedSaved()` /
`strategy()`，第 6 课直接用 `CompactionBoundary.from(边界事件)`，不自己解析 payload。

## 实施记录

分支 `feature/session-course`，按 `docs/superpowers/plans/2026-11-28-session-course.md` 的 Task 0–9 执行。提交依次为
465504d4（设计稿与计划）、e498a6af（取证程序）、93d7d90b（第 3 课）、2dc4b7df（第 4 课）、125b4415（第 8 课）、
be076c73（第 5 课观察点）、df5774bd（第 6 课）、b0d89803（第 7 课）、92d600c0（菜单重排）、c6822d3b（真机输出修正）、
7a03a15f（README）。agent-demo 测试 36 例全绿（原 20 + 新增 16），都不需要 API key；整仓 `mvn -DskipTests package`
BUILD SUCCESS（2026-11-28 最终一次）。

### 真机输出（2026-11-28，DeepSeek）

- 示例 3 / 4 / 8 不需要 key，输出原样贴进 README。示例 3 的 SystemMessage 拒绝文案只显示首句——全文四百多字符，
  会淹没「系统提示词是配置」这个要点。
- 示例 5：两轮后日志 4 条、无 SYSTEM 事件；脚本化模型记录到的 prompt 类型序列为 `[SYSTEM, USER]` /
  `[SYSTEM, USER, ASSISTANT, USER]`，证明系统提示词每次都发、只是不存。
- 示例 6：条数表 (2,2)(4,4)(6,6)(9,4)(11,6)；边界行「点名保留 #5 #6 #7 #8，覆盖 4 条」；第二幕「点名保留 #3 #4 #5 #6，覆盖 2 条」。
- 示例 7：日志 / 视图 9/4 → 13/8；模型调用 `conversation_search({"query": "暗号, 项目, 代号", "match": "any"})` 后一次答出。
  代码直调 `searchEvents("海棠")` 命中 2–5 条不等——**真机上后面几轮闲聊的回答也会提到『海棠』**（模型自己把暗号带进了闲聊），
  所以命中数不固定、其中一部分仍在视图里；输出改为按 `EventFilter.active()` 现算标注「仍在视图里 / 不在视图里」。

### 与设计的出入

1. **第 8 课的日志条数**：§5.6 写「日志 10 条」，实际是进度事件夹在用户消息与回答之间（U P A × 3 = 9 条），认领后再 +1 = 10 条；
   README 与输出按实际写。
2. **第 7 课拆成 `seed` / `recall` 两步**：§5.5 只有一个 `seedAndRecall`。真机上轮次日志（在它内部打印）抢在「第 4 轮压缩后 /
   先用代码搜」之前出现，拆开后 `run()` 按叙述顺序调用，测试同步改为两步断言。
3. **第 7 课代码搜索命中的标注**：§5.5 一律标「在日志里，不在视图里」；真机上闲聊轮次也含关键词且仍在视图里，改为现算。
4. **`describePayload` 用例的键**：`SessionEvent` 的 payload 是 `Map.copyOf(...)`，对 {step, percent} 的迭代序恰好是字典序，
   用这两个键抓不到「不排序」的变异；改用 {task, phase, percent, step}（迭代序 ≠ 字典序）。
5. **测试数**：新增 16 而不是计划里的 10——第 3 课 6 例（多一条「回合起点之前的事件自成一组」）、第 4 课 3、第 8 课 4
   （多一条 `tryClaim` 单独可用）、第 5 课 +1、第 6 课 +1、`AgentDemoApplicationTest` +1。

### TDD 与变异证据

每个用例都先看到红（编译失败 = 目标类 / 方法不存在），再做变异确认断言有效：

- 第 3 课：`splitTurns` 改按 `hasToolCalls` 切 → `expected: <[2, 4, 2]> but was: <[3, 5]>`（两条用例红）；`describeSession`
  永远输出「永不」→ **首次变异没红**（用例只断言了前缀与 metadata），补上过期时间断言后再变异 →
  `sessionCarriesIdentityAndOwnerNotMessages` 红。
- 第 4 课：`describeWindow` 改用窗口下标 → `expected: <6 条：#3 #4 #5 #6 #7 #8> but was: <6 条：#1 #2 #3 #4 #5 #6>`；
  `lastN(2)`→`lastN(3)` → id 列表不等。`lastN(4)`→`lastN(6)` 不会红（6 条原窗口恰好从回合起点开始）——库行为，计划已预见。
- 第 8 课：`tryClaim` 改用 `appendEvent` → `expected: <false> but was: <true>`；`describePayload` 不排序 → 首次没红（出入 4），换键后红。
- 第 5 课：红 = `promptTypeSequences` 不存在（把 `ScriptedChatModel` 的改动 stash 掉复现）。刻画库行为的用例首跑即绿，
  用变异确认断言有效：`ChatClient` 去掉 `defaultSystem` → `expected: <[[SYSTEM, USER], …]> but was: <[[USER], [USER, ASSISTANT, USER]]>`。
- 第 6 课：红 = 两条用例（前缀 `✗ #7` ≠ `⊥ #7`、边界行没有「点名保留」）。`coveredEventCount` 改成 `log.size() - preserved.size()` → 红。
- 第 7 课：红 = `codeHits` 不存在；拆两步后再红 = `seed` / `recall` 不存在。首跑绿时发现用例自身写错（拿召回后的 3 条命中
  比召回前的 2 条），修的是用例不是实现。
- 菜单重排：红 = `[1..10] ≠ [1..13]`、`demos.get(9)` 标题不符。

### 未做 / 留给后续

- CI 的 JDK 17 一侧仍未本地验证（本机 JDK 21），合并后由 CI 裁定。
- `-parameters` 是否开启仍留给用户；第 6 课 README 里的 `arg0` 说明照旧。
- Extension Points 后三节（advisor 包在会话 advisor 外面、装饰 `SessionService`、自定义仓库）与 JDBC 页「实现一个仓库」只给了链接。
