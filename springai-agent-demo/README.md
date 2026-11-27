# springai-agent-demo —— Spring AI 智能体能力（原始 API · 纯 Java）

**不依赖 Spring Boot**，用 Spring AI 原始库演示智能体能力。`ChatClient` 等对象同样在
`AgentDemoApplication.main` 里手动创建。

## 运行

```bash
export DEEPSEEK_API_KEY=你的key          # 示例 3、4、8 不调模型，没有 key 也能跑
mvn -pl springai-agent-demo -am package
java -jar springai-agent-demo/target/springai-agent-demo.jar
```

## 示例清单

| 菜单项 | 示例 | 关键类 | 你将学到 |
|------|------|--------|---------|
| 1 | 工具调用 | `ToolCallingDemo` | 用 `@Tool` 定义方法、`tools(...)` 注册，让模型按需调用 Java 代码 |
| 2 | 对话记忆（ChatMemory，已弃用） | `ChatMemoryDemo` | 用 `MessageWindowChatMemory` + `MessageChatMemoryAdvisor` 实现多轮记忆；留着是为了读旧代码、与示例 5 对照 |
| 3 | 会话基础：会话、事件、回合、视图 | `SessionBasicsDemo` | 不调模型，只用 `SessionService` 手工建会话、追加事件、读日志——先看清会话长什么样（不需要 key） |
| 4 | 事件过滤：读日志、读视图、开窗口 | `SessionEventFilterDemo` | `EventFilter` 的 `all()` / `active()` / `lastN(n)` 与按类型筛；窗口永远对齐回合起点（不需要 key） |
| 5 | 会话记忆：接入 ChatClient | `SessionMemoryDemo` | `SessionAdvisors` 的两个 advisor 替你做示例 3 里手写的 append / read；系统提示词不进会话 |
| 6 | 会话压缩：日志与视图 | `SessionCompactionDemo` | 压缩只往日志追加一条按 id 点名的边界、不改写日志；边界永远落在回合之间 |
| 7 | 会话召回：找回被压缩的内容 | `SessionRecallDemo` | 被压缩的内容仍在日志里：代码用 `searchEvents` 直接搜，模型用 `conversation_search` 工具自己搜 |
| 8 | 自定义事件（进阶） | `SessionCustomEventDemo` | 事件类型就是一个名字；运行状态记进日志、取最新一条；带版本号的追加让两个写者只成一个（不需要 key） |
| 9 | 多步 Agent | `MultiStepAgentDemo` | 模型自动规划并连续调用多个工具完成一个任务 |
| 10 | Advisor 顺序（ChatMemory，已弃用） | `ToolMemoryAdvisorDemo` | `ToolCallingAdvisor` 配合 `MessageChatMemoryAdvisor`，演示两者**顺序**决定工具调用的中间消息是否进入记忆（只对 ChatMemory 成立） |
| 11 | 工具搜索 | `ToolSearchDemo` | `ToolSearchToolCallingAdvisor` 实现"按需发现工具"，工具很多时省 token |
| 12 | Skill 技能 | `SkillToolDemo` | 第三方 `spring-ai-agent-utils` 的 `SkillsTool`：把"可复用的领域指令"按需注入对话 |
| 13 | TodoWrite 任务清单 | `TodoWriteToolDemo` | 第三方 `spring-ai-agent-utils` 的 `TodoWriteTool`：让 Agent 显式维护任务列表并实时展示进度 |

> Spring AI 2.1.0 起 `ChatMemory`、`MessageWindowChatMemory`、`MessageChatMemoryAdvisor` 都已标弃用（3.0 移除），
> 官方继任者是**会话记忆（Session Memory）**。示例 2、10 保留旧写法是为了对照，新项目请用示例 3–8 的写法。
> 会话示例只多两个依赖：`spring-ai-session` 与 `spring-ai-session-advisor`（都不依赖 Spring Boot，版本走 `spring-ai-bom`）。

## 会话（Session）课程：示例 3–8

Spring AI 2.1 的 Session Memory 在[官方参考文档](https://docs.spring.io/spring-ai/reference/api/session.html)里是一节九页的内容，
示例 3–8 按它的页序排成一门小课，**顺序不要跳**——每一课只用前面课已经教过的 API：

| 课 | 对应官方页 | 本课核心认知（跑完记得住的一句话） | 调模型 |
|---|---|---|---|
| 3 | [Concepts](https://docs.spring.io/spring-ai/reference/api/session/concepts.html) | 会话 = 一份只追加的事件日志；回合 = 一条用户消息到下一条用户消息之前；视图 = 发给模型的那部分（没压缩时就是整份日志） | 否 |
| 4 | [Event Filtering](https://docs.spring.io/spring-ai/reference/api/session/event-filter.html) | `EventFilter` 只决定「读回来什么」，从不改变日志；`lastN(n)` 的 n 是下限不是上限——窗口永远向前扩到回合起点 | 否 |
| 5 | [ChatClient Integration](https://docs.spring.io/spring-ai/reference/api/session/chat-client.html) · [System Messages](https://docs.spring.io/spring-ai/reference/api/session/system-messages.html) | 两个 advisor 替你做了第 3 课手写的 append / read：每次请求把视图拼进 prompt、把问答追加进日志；系统提示词是配置，不进会话 | 是 |
| 6 | [Compaction](https://docs.spring.io/spring-ai/reference/api/session/compaction.html) | 压缩只追加一条按 id 点名的边界、不改写日志；边界永远落在回合之间 | 是 |
| 7 | [Recall](https://docs.spring.io/spring-ai/reference/api/session/recall.html) | 压缩拿走的是「模型看到的」，不是「存下来的」：代码用 `searchEvents` 直接搜，模型用 `conversation_search` 自己搜 | 是 |
| 8 | [Extension Points](https://docs.spring.io/spring-ai/reference/api/session/extending.html) | 事件类型就是一个名字，数据放 payload；状态 = 某类型最新的一条事件；带版本号的 `appendEvents` 让两个写者只成一个 | 否 |

落库（官方 [JDBC Repository](https://docs.spring.io/spring-ai/reference/api/session/jdbc.html) 页）在 `springai-boot-demo` 的「会话落库」示例里讲。

## 示例 3 详解：会话基础——会话、事件、回合、视图

**是什么**：会话（Session）是一次连续对话的身份，只有 `id` / `createdAt` / `expiresAt` / `metadata`，
**不带消息**；消息以事件（`SessionEvent`）的形式存在仓库里，一个会话的全部事件按追加顺序排成一份**只追加的日志**。
**为什么存在**：大模型无状态，多轮对话要把历史一起发给它；`ChatMemory` 用「每个会话一个 `List<Message>`」存历史，
窗口一淘汰就没了，而事件日志不丢历史，才能在其上做压缩（示例 6）和召回（示例 7）。
**什么时候用**：需要多轮记忆的新项目；想读懂 advisor 替你做了什么（示例 5）之前，先手动走一遍。

这一课**不调模型**，只用 `SessionService` 手工追加 3 个回合、再读回来：

```java
SessionService sessions = DefaultSessionService.builder()
        .sessionRepository(InMemorySessionRepository.builder().build())     // 内存仓库：进程退出即丢（落库见 boot-demo）
        .build();
Session session = sessions.create(CreateSessionRequest.builder()
        .id("demo-basics")
        .metadata(SessionAttributes.PRINCIPAL_NAME, "alice")                 // 会话没有 owner 字段，归属是 metadata
        .build());

sessions.appendMessage("demo-basics", UserMessage.builder().text("Spring AI 的 Session 是什么？").build());
sessions.appendMessage("demo-basics", AssistantMessage.builder().content("它是一份只追加的事件日志。").build());
// ……回合 2 带一次工具调用：user → assistant(toolCalls) → tool → assistant，共 4 条……

List<SessionEvent> log = sessions.getEvents("demo-basics", EventFilter.all());     // 整份日志
List<SessionEvent> view = sessions.getEvents("demo-basics", EventFilter.active()); // 视图：没压缩时 = 日志
```

真实运行片段（id 与时间每次不同）：

```
会话 demo-basics：创建于 01:26:48，过期于 2027-01-27 01:26（服务默认 60 天），metadata={principalName=alice}
会话（Session）本身不带消息：它只是身份（id / 创建时间 / 过期时间 / metadata）；消息存在仓库里，通过 SessionService 读写。

事件日志（8 条，只追加、不修改）——▶ 标记回合起点（用户消息）：
  ▶ #1  user       826cdbfd  01:26:48.936  Spring AI 的 Session 是什么？
    #2  assistant  53ef53d7  01:26:48.937  它是一份只追加的事件日志。
  ▶ #3  user       1df6c1c1  01:26:48.937  那它和 ChatMemory 有什么区别？
    #4  assistant  d9382a63  01:26:48.937  🔧 searchDocs({"query":"ChatMemory vs Session"})
    #5  tool       b7ca192e  01:26:48.937  ChatMemory 是消息列表；Session 是事件日志，每条带 id / …
    #6  assistant  014bdba2  01:26:48.937  区别在于：事件只会追加，所以能压缩（示例 6）、能召回（示例 7）。
  ▶ #7  user       99012916  01:26:48.937  举个例子？
    #8  assistant  8607c87a  01:26:48.937  比如压缩：只往日志追加一条边界，不改写任何一条。
每条事件（SessionEvent）自带：id（UUID，上面显示前 8 位）、所属会话、时间戳、事件类型（MESSAGE）、消息类型（user / assistant / tool）。

回合（turn）：一条用户消息 + 到下一条用户消息之前的全部内容。上面 8 条事件 = 3 个回合：
  回合 1：#1–#2（2 条，纯问答）
  回合 2：#3–#6（4 条，含一次工具调用：请求 → 结果 → 最终回答）
  回合 3：#7–#8（2 条，纯问答）

视图（view）：日志里发给模型的那部分。没有压缩时视图 = 整份日志：
  getEvents(id, EventFilter.active()) → 8 条，与日志一一对应；getActiveMessages(id) → 8 条消息。

会话属于谁：会话没有 owner 字段，归属是 metadata 里的 principalName（SessionAttributes.PRINCIPAL_NAME），用 findByMetadata 按它列出会话。
  findByMetadata(principalName, "alice") → [demo-basics]
  findByMetadata(principalName, "bob")   → [demo-basics-bob]

试一试：往会话里存一条 SystemMessage → IllegalArgumentException: Storing a SystemMessage in session 'demo-basics' is disabled.
  系统提示词是配置不是对话：每次请求从代码给（ChatClient 的 defaultSystem / .system），不进会话——示例 5 会看到它确实不在日志里。
```

**实现要点：**
- 四个词先用 Java 的话说清：**会话** = 身份（`Session` 值对象，不带消息）；**事件** = 日志的一行（`MESSAGE` 事件包一条
  user / assistant / tool 消息，多出 id / 所属会话 / 时间戳 / 类型）；**回合** = 一条用户消息到下一条用户消息之前
  （`SessionEvent.isTurnStart()` 为真的事件开一个回合，助手回复、工具调用、工具结果都算在回合里）；
  **视图** = 日志里发给模型的那部分（`EventFilter.active()`；没压缩时就是整份日志）。
- 带工具调用的回合在日志里是 4 条：`user → assistant（🔧 请求调用）→ tool（结果）→ assistant（最终回答）`。
  工具结果消息的 `getText()` 是空串，内容在 `getResponses()` 里（渲染日志行时要注意）。
- `create` 指定已被占用的 id 会抛 `SessionAlreadyExistsException`，已有会话不受影响；「第一次用、可能已被别人建了」的场景用
  `findOrCreate`。内存仓库对不存在的会话 `append` 会抛 `Session not found`，所以**先 create 再 append**。
- 会话服务建的会话默认 60 天过期（`defaultTimeToLive`），过期清理要自己调 `deleteExpiredSessions(Instant)`（官方：不会自动跑）。
- 行为由单测钉住（不需要 key）：`SessionBasicsDemoTest`。

## 示例 4 详解：事件过滤——读日志、读视图、开窗口

**是什么**：`EventFilter` 决定 `getEvents(id, filter)` 读回来什么——整份日志（`all()`）、视图（`active()`）、最近 n 条
（`lastN(n)`），再加按事件类型 / 消息类型筛。**为什么存在**：后面三课到处要用这三种读法；更重要的是它是**读侧**过滤器——
被排除的事件仍在日志里，只是不出现在这一次的读结果中。**什么时候用**：想自己读历史（审计、调试、给模型拼 prompt）、
想限制模型看到最近多少条而不压缩时。

沿用示例 3 的那段对话，只做读（真实运行片段）：

```
① 读整份日志 vs 读视图
  EventFilter.all()      → 8 条    日志里的一切，包括将来会被压缩覆盖的事件与压缩边界本身
  EventFilter.active()   → 8 条    视图：发给模型的那部分。没压缩时与日志相同；示例 6 压缩后两者才分开

② 开窗口：lastN(n) 取最近 n 条——n 是下限，不是上限
  lastN(4)  → 6 条：#3 #4 #5 #6 #7 #8    窗口落在回合中间，向前扩到回合起点 #3
  lastN(3)  → 6 条：#3 #4 #5 #6 #7 #8    同上
  lastN(2)  → 2 条：#7 #8                正好是一个完整的回合
  lastN(1)  → 2 条：#7 #8                窗口落在回合中间，向前扩到回合起点 #7
  窗口永远对齐回合起点（isTurnStart）：模型不会拿到「没有工具调用的工具结果」，也不会拿到「没有提问的回答」。

③ 按类型筛
  messageTypes(USER)     → 3 条：#1 #3 #7
  eventTypes(MESSAGE)    → 8 条    （EventFilter.active() 就是 activeView(true) + eventTypes(MESSAGE)）
  再读 all()             → 8 条    被筛掉的事件一直在日志里，过滤只影响这一次读的结果
```

```java
sessions.getEvents(id, EventFilter.all());                    // 整份日志，含被压缩覆盖的事件与边界
sessions.getEvents(id, EventFilter.active());                 // 视图里的 MESSAGE 事件：发给模型的那部分
sessions.getEvents(id, EventFilter.lastN(4));                 // 最近 4 条，向前扩到回合起点
sessions.getEvents(id, EventFilter.builder()                  // 自己拼：只看用户消息
        .messageTypes(Set.of(MessageType.USER)).build());
```

**实现要点：**
- `lastN(n)` 的 n 是**下限**：窗口落在回合中间时向前扩到最近的回合起点，所以 `lastN(4)` 与 `lastN(3)` 读到同一批、
  `lastN(1)` 也给 2 条。这是 `maxMessages` 的替代物——窗口按事件数计，但切口始终对齐回合。
- `active()` = `activeView(true)` + `eventTypes(MESSAGE)`：只有 `MESSAGE` 事件参与拼 prompt 与压缩，自定义事件（示例 8）
  用 `eventTypes(...)` 从整份日志里读。
- 想限制模型看到最近多少条而**不压缩**：把窗口配到记忆 advisor 上，日志 10 条全在，第 4、5 轮模型各只拿到 5 条
  （窗口里的 4 条历史 + 新提问）——数字由 `SessionMemoryExtrasTest` 钉住：

  ```java
  List<Advisor> advisors = SessionAdvisors.builder(sessions)
          .memory(memory -> memory.eventFilter(EventFilter.active().toBuilder().lastN(4).build()))
          .build();
  ```
- `merge`：advisor 读历史时用的是 `配置的 filter.merge(本次请求的 filter)`——类型与窗口以请求级为准，两个标志取或，
  而且一定会 merge 进 `active()`，被压缩覆盖的事件不会漏进 prompt。
- 「哪些消息根本不存」是写侧的 `MessageFilter`（示例 5 的 README）。
- 行为由单测钉住：`SessionEventFilterDemoTest`。

## 示例 5 详解：会话记忆——接入 ChatClient

**是什么**：`SessionAdvisors.builder(sessions).build()` 一次建好两个 advisor，挂到 `ChatClient` 上，让它变成一个
**无状态**的「驾驭者」（harness）：会话是状态，跑在会话上的不是。**为什么存在**：示例 3 里手工 `appendMessage` / 读视图，
真实对话里总不能每轮都手写——advisor 替你做，而且做得更对（工具循环的每一轮都从会话重建 prompt）。
**什么时候用**：用 `ChatClient` 做多轮对话的新项目。

接线两步：建会话服务（内存仓库，进程退出即丢；落库见 `springai-boot-demo` 的「会话落库」示例），再按请求带上会话 advisors 与会话 id：

```java
SessionService sessions = DefaultSessionService.builder()
        .sessionRepository(InMemorySessionRepository.builder().build())
        .build();
List<Advisor> sessionAdvisors = SessionAdvisors.builder(sessions).build();   // 回合 advisor + 记忆 advisor

chatClient.prompt()
        .user("我最喜欢的编程语言是 Java，请记住。")
        .advisors(sessionAdvisors)
        .advisors(SessionAdvisors.session(sessionId))   // 这次请求用哪个会话
        .call()
        .content();
```

和示例 2 是同一个两轮场景，跑出来是这样（DeepSeek 真实运行片段；id 与时间每次不同）：

```
第1轮 问：我最喜欢的编程语言是 Java，请记住。
第1轮 答：好的，我记住了：你最喜欢的编程语言是 **Java**。 不过需要说明一下：我只能在这轮对话中记住这一点，无法跨会话持久保存。……

第 2 轮请求会带上这段历史（2 条，模型看到的就是它们）：
  #1  user       f8733b19  01:25:27.046  我最喜欢的编程语言是 Java，请记住。
  #2  assistant  3b5cbe41  01:25:28.887  好的，我记住了：你最喜欢的编程语言是 **Java**。 不过需要说明一下：我只能在这轮对话中记住这一点，无法跨会话持久…

第2轮 问：我刚才说我最喜欢的编程语言是什么？
第2轮 答：你刚才说，你最喜欢的编程语言是 **Java**。

会话 user-1 的事件日志（4 条，只追加、不修改）：
  #1  user       f8733b19  01:25:27.046  我最喜欢的编程语言是 Java，请记住。
  #2  assistant  3b5cbe41  01:25:28.887  好的，我记住了：你最喜欢的编程语言是 **Java**。 不过需要说明一下：我只能在这轮对话中记住这一点，无法跨会话持久…
  #3  user       643b646d  01:25:28.888  我刚才说我最喜欢的编程语言是什么？
  #4  assistant  eb63cceb  01:25:29.434  你刚才说，你最喜欢的编程语言是 **Java**。
注意：共享 ChatClient 配了 defaultSystem，模型每次请求都收到系统提示词，但日志里没有 system 事件——系统提示词是配置，每次从代码给，不进会话（示例 3 试过直接存会被拒绝）。
```

日志里这 4 条，正是示例 3 里你手写的那 4 次 `appendMessage`——这里是 advisor 做的。两个 advisor 各管一段：

| advisor | 什么时候经过 | 做什么 |
|---|---|---|
| `SessionMemoryAdvisor` | 每一次模型调用（在工具循环**内侧**） | 按会话 id 找 / 建会话 → 读视图拼进 prompt → 存下本次的用户消息（或工具结果）→ 模型回答后存回复 |
| `SessionTurnAdvisor` | 每次 `ChatClient` 调用一次（包住整个回合，含工具循环） | 建会话、补上一回合遗留的工具结果、**回合结束后触发压缩**（本示例先不配，示例 6 再配） |

**实现要点：**
- 会话 id 的 context key 与 `ChatMemory.CONVERSATION_ID` 是同一个（`chat_memory_conversation_id`），所以示例 2 的两轮场景
  可以原样搬过来对照。会话 id **每次请求都必须带**，没有默认值：共享一个默认会话会把不同用户的历史悄悄合并。
- 会话 advisors 一律**按请求传入**，不挂到共享 `ChatClient` 的 `defaultAdvisors` 上：会话记忆 advisor 要求每个请求都带
  会话 id，漏了直接抛 `IllegalStateException`，挂成默认会让其它示例全部失败。
- **系统提示词不进会话**：`defaultSystem` / `.system(..)` 每次请求从代码给，advisor 负责把它放在 prompt 最前面；日志里
  没有 SYSTEM 事件（单测断言模型每次都收到 `[SYSTEM, USER, …]`，日志只有 user / assistant）。直接往会话里存会被拒绝，
  开启方式见下文「延伸」。
- 官方文档：[ChatClient Integration](https://docs.spring.io/spring-ai/reference/api/session/chat-client.html)
  （advisor 的 context keys、工具调用完整性、流式）、[System Messages](https://docs.spring.io/spring-ai/reference/api/session/system-messages.html)。

## 示例 6 详解：会话压缩——日志与视图

**是什么**：一轮结束后，如果视图里的回合数超过阈值，就往日志末尾**追加一条 `COMPACTION` 边界事件**，按 id 点名从这一刻起
视图由哪些事件组成。**为什么存在**：日志只增不减，而模型的上下文窗口有限；删旧消息会丢历史，追加边界既缩小了视图，
又完全不改日志。**什么时候用**：长对话、Agent 的长任务。

```java
List<Advisor> advisors = SessionAdvisors.builder(sessions)
        .compaction(new TurnCountTrigger(3),                              // 视图超过 3 个回合就压缩
                WindowCompactionStrategy.builder().lastTurns(2).build())  // 只留最近 2 个回合
        .build();
```

触发条件与保留窗口都按**回合**数计（示例 3 讲过：一个回合 = 一条用户消息及其后的全部内容，含工具调用）。
第一幕连聊 5 轮、每轮请它记住一件事（DeepSeek 真实运行片段）：

```
轮次   日志   视图
  1      2      2
  2      4      4
  3      6      6
  4      9      4    ← 第 4 轮后触发压缩：日志多 1 条边界，视图缩回最近 2 个回合
  5     11      6    ← 第 5 轮发出时，模型拿到的是视图里的 4 条历史 + 新提问，不是日志的 9 条

事件日志（11 条，只增不减）——✓ 还在视图里，✗ 已被压缩覆盖，⊥ 压缩边界（本身不属于视图）：
  ✗ #1  user       13281d37  01:25:30.277  请记住：我住在杭州。  ← 已被压缩覆盖：仍在日志里，可召回（见示例 7）
  ✗ #2  assistant  84bb0331  01:25:31.029  好的，我记住了：你住在杭州。之后如果有和杭州相关的信息（比如本地天气、出行、生活服务等），我可以结合这一点来帮你。有什么…  ← 已被压缩覆盖：仍在日志里，可召回（见示例 7）
  ✗ #3  user       66b125a9  01:25:31.030  请记住：我养了一只猫，叫团子。  ← 已被压缩覆盖：仍在日志里，可召回（见示例 7）
  ✗ #4  assistant  504898fd  01:25:31.749  好的，我记住了：你养了一只猫，叫团子。🐱 之后聊到宠物相关的事，我会想到团子。  ← 已被压缩覆盖：仍在日志里，可召回（见示例 7）
  ✓ #5  user       14e7b77e  01:25:31.749  请记住：我周末喜欢爬山。
  ✓ #6  assistant  b7938bee  01:25:32.612  好的，我记住了：你周末喜欢爬山。⛰️ 结合你住在杭州，之后如果聊到周末去处、杭州周边爬山路线，我也可以帮你一起看看。
  ✓ #7  user       67fa62e3  01:25:32.613  请记住：我最近在学 Rust。
  ✓ #8  assistant  a2116e15  01:25:33.389  好的，我记住了：你最近在学 Rust。🦀 目前已记下：你住在杭州、养了一只叫团子的猫、周末喜欢爬山、最近在学 Rust…
  ⊥ #9  COMPACTION  e4ff0b4c  01:25:33.393  ← 压缩边界：点名保留 #5 #6 #7 #8，覆盖 4 条；只追加这一条，上面任何一条都没被改写
  ✓ #10  user       ec0730c5  01:25:33.394  请记住：我最喜欢的编程语言是 Java。
  ✓ #11  assistant  fe398b34  01:25:35.096  好的，我记住了：你最喜欢的编程语言是 Java。☕ 目前记下的偏好有： - 周末喜欢爬山 - 最近在学 Rust - 最…
```

第 3 轮后不压缩，因为触发条件是「回合数**大于** 3」。日志从 6 条变 9 条：多出来的 3 条里，2 条是第 4 轮的一问一答，
1 条是边界；前 6 条原样不动。**视图是按 id 点名的，不是按位置切的**：边界事件（`CompactionBoundary`）的 payload 里记着
`preservedEventIds`（保留的 #5–#8）、`pinnedEventIds` / `summaryEventIds`（配了摘要器才有）和 `coveredEventCount`（被覆盖的只计数、
不点名）；之后每次 `EventFilter.active()` 都从最新边界出发投影：点名的几条 + 边界之后追加的一切。

第二幕换一段会话，第 2 轮调用工具，配置改成「超过 1 个回合就压缩、只留最近 1 个回合」（节选）：

```
  ✗ #1  user       f31657ae  01:25:35.176  你好  ← 已被压缩覆盖：仍在日志里，可召回（见示例 7）
  ✗ #2  assistant  c13cdbc4  01:25:35.965  你好！我是你的中文 AI 助手 😊 我可以帮你做这些事，比如： - 查询某个城市的**当前天气**（告诉我城市名就行）…  ← 已被压缩覆盖：仍在日志里，可召回（见示例 7）
  ✓ #3  user       a733da90  01:25:35.969  北京天气怎么样？
  ✓ #4  assistant  796c8149  01:25:36.661  🔧 getWeather({"arg0": "北京"})
  ✓ #5  tool       90dd0356  01:25:36.666  "北京：晴，26℃，微风"
  ✓ #6  assistant  bc1c9b51  01:25:37.266  北京现在天气不错 ☀️ - **天气**：晴 - **气温**：26℃ - **风力**：微风 温度适中、阳光晴好，挺适…
  ⊥ #7  COMPACTION  33f6f89f  01:25:37.267  ← 压缩边界：点名保留 #3 #4 #5 #6，覆盖 2 条；只追加这一条，上面任何一条都没被改写
压缩后的视图恰好是整个工具回合（4 条）：压缩按整回合切，不会让模型看到一个没有结果的工具调用。
```

**实现要点：**
- 工具调用和工具结果**一定**入日志（不受过滤影响）。所以带工具的一轮在日志里是 4 条：
  `user → assistant（🔧 请求调用）→ tool（结果）→ assistant（最终回答）`——就是示例 3 回合 2 的形状。
- 这和示例 10 的结论正好相反：`MessageChatMemoryAdvisor` 默认在工具循环**外层**，只记提问与最终回答；
  `SessionMemoryAdvisor` 默认在工具循环**内侧**，每一轮都经过它。「模型看到什么」改由视图控制，不再靠 advisor 的先后。
- 触发器还有按 token 估算的 `TokenCountTrigger`、多个条件取或的 `CompositeCompactionTrigger.anyOf(..)`；窗口还有
  `lastEvents(n)` / `tokenBudget(n)`。条数由单测钉住（脚本化模型，不需要 key）：`SessionCompactionDemoTest`。
- 入参里的 `arg0` 就是 `WeatherTools.getWeather` 的 `city` 形参：本模块编译没开 `-parameters`，形参在工具 schema 里叫 `arg0`，
  模型照 schema 传参。
- 参考官方文档：[Compaction](https://docs.spring.io/spring-ai/reference/api/session/compaction.html)（含「切口落在回合中间怎么办」
  等七种边界情况）。

## 示例 7 详解：会话召回——找回被压缩的内容

**是什么**：按关键词搜**整份日志**的读 API——代码直接调 `sessions.searchEvents(id, EventQuery.keyword(..))`，模型用同一份搜索
的 `conversation_search` 工具（`SessionRecallTools`）。**为什么存在**：压缩拿走的是「模型看到的」，不是「存下来的」；
被覆盖的内容仍在日志里，没理由找不回来。**什么时候用**：对话已经压缩过，而用户问起了更早的事。

```java
// 代码直调：搜整份日志，按时间先后返回，一页最多 10 条
List<SessionEvent> hits = sessions.searchEvents(sessionId, EventQuery.keyword("海棠"));

// 交给模型：注册工具 + 让 advisor 把会话 id 放进工具上下文
List<Advisor> advisors = SessionAdvisors.builder(sessions)
        .compaction(new TurnCountTrigger(3), WindowCompactionStrategy.builder().lastTurns(2).build())
        .sessionIdInToolContext(true)
        .build();
chatClient.prompt().user("我最早告诉你的项目暗号是什么？")
        .tools(SessionRecallTools.builder(sessions).build())
        .advisors(advisors)
        .advisors(SessionAdvisors.session(sessionId))
        .call().content();
```

前 4 轮：第 1 轮记住暗号，其余闲聊；第 4 轮后触发压缩，暗号那一轮（日志第 1、2 条）离开视图。先用代码搜，再让模型自己来
（DeepSeek 真实运行片段）：

```
第 4 轮压缩后：日志 9 条 / 视图 4 条——暗号那一轮已不在视图里。
先用代码直接搜整份日志：searchEvents("demo-recall", EventQuery.keyword("海棠")) → 4 条：
  #1  user       a3d77389  01:27:07.571  请记住：我的项目暗号是『海棠』。  ← 在日志里，不在视图里
  #2  assistant  65019ae4  01:27:08.642  好的，记住了：你的项目暗号是**『海棠』**。 在本次对话中，我会一直记得这个暗号。需要说明的是，我的记忆仅限于当前对话…  ← 在日志里，不在视图里
  #4  assistant  6abf4c42  01:27:09.923  是啊，天气好的时候心情也会跟着轻松一些。☀️ 要是想趁好天气安排点外出的事，或者回到手头的活儿上——比如『海棠』项目那边…  ← 在日志里，不在视图里
  #6  assistant  385b6d08  01:27:10.941  中午一碗面，简单又舒服。🍜 下午要是继续忙『海棠』项目，记得适当起来活动活动；要是有什么需要我帮忙的，随时说。  ← 仍在视图里

再让模型自己来——第 5 轮问暗号，并注册会话搜索工具 conversation_search：

  ┌─ 第 1 轮 ──────────────
  │ ↗ 本轮模型可用工具: conversation_search
  │ ↘ 模型决定: 请求调用工具 → conversation_search({"query": "暗号, 项目, 代号", "match": "any"})
  └────────────────────────
  ┌─ 第 2 轮 ──────────────
  │ ↗ 本轮模型可用工具: conversation_search
  │ ↩ 工具返回: {"results":[{"timestamp":"2026-11-27T17:27:07.571274Z","type":"user","text":"请记住：我的项目暗号是『海棠』。"},{"timestamp":"2026-11-27T17:27:08.642992Z","type":"assistant","t…
  │ ↘ 模型决定: 直接回答 → 我查了一下本次会话记录，你最早说的项目暗号是**『海棠』**。当时你发的原话是：“请记住：我的项目暗…
  └────────────────────────

第 5 轮 答：我查了一下本次会话记录，你最早说的项目暗号是**『海棠』**。当时你发的原话是：“请记住：我的项目暗号是『海棠』。”

召回之后：日志 13 条 / 视图 8 条。旧事件没有回到视图：进上下文的只是搜索带回的一段摘录，暗号那一轮仍然只在日志里。
```

搜索覆盖**整份日志**：被压缩覆盖的 #1、#2 搜得到，还在视图里的 #6（这轮闲聊恰好也提到了暗号）也搜得到——每条命中都按
`EventFilter.active()` 现算标注。工具返回的是一段 JSON 摘录（`timestamp` / `type` / `text`，默认每页 10 条、每条最长 1000 字），
不是把旧事件塞回上下文：召回之后视图只多了这一轮自己的 4 条（问、请求调用、工具结果、答）。

**实现要点：**
- `EventQuery` 支持多关键词（`keywords(..)`，逗号分隔给工具）、`matchMode`（`ANY` / `ALL`）、`messageTypes`、`since`、分页；
  关键词按字面匹配（`%` `_` `[` 不是通配符），只搜消息事件、不搜合成事件、一次只搜一个会话。
- `SessionRecallTools` 从**工具上下文**里取会话 id。`sessionIdInToolContext(true)` 让 advisor 自动放进去；不开的话调用方得每次
  手写 `.toolContext(Map.of(SessionRecallTools.SESSION_ID_CONTEXT_KEY, sessionId))`，漏了工具循环会直接报错
  （`ToolContext is required by the method as an argument`）。开了的代价：本次调用里的**每个**带 `ToolContext` 的工具都看得到会话 id，
  MCP 服务器也会收到它（官方给了 `ToolContextToMcpMetaConverter` 的排除写法）。
- 提问里带了「用会话搜索工具查」的引导，让真机演示稳定；不引导时模型可能直接答「不知道」。
- 观察手段同示例 11、12：示例自带的 `RoundLoggingAdvisor` 按轮次打印。工具循环关掉了自带历史，下一轮请求里只带工具结果，
  所以「工具返回」那一行就是 `conversation_search` 原样返回的 JSON。
- 参考官方文档：[Recall](https://docs.spring.io/spring-ai/reference/api/session/recall.html)。

## 示例 8 详解：自定义事件（进阶）——把运行状态记进日志

**是什么**：事件类型就是一个名字（`EventType.of("DEMO.PROGRESS")`），不是 `MESSAGE` 的事件用 `payload`（一个 Map）记任意
运行状态——任务进度、认领、审批……**为什么存在**：前面几课的事件都是「谁说了什么」；Agent 的运行过程中还有大量「发生了什么」
（进行到哪一步、谁在处理、花了多少），它们和消息躺在同一份日志里，才有完整的时间线，而且日志只追加、永不改写。
**什么时候用**：想把运行状态与会话放在一起追溯；多个写者可能同时改同一个状态。学不完可以跳过，不影响前七课。

这一课**不调模型**（真实运行片段）：

```
第一幕：自定义事件类型——EventType.of("DEMO.PROGRESS")，数据放 payload
  日志（9 条，只追加）——▶ 回合起点；进度事件夹在用户消息与回答之间：
  ▶ #1  user       be92ab55  01:25:17.852  帮我查一下明天的天气，再整理成一句提醒。
    #2  DEMO.PROGRESS  c419e9ff  01:25:17.852  {percent=20, step=research}
    #3  assistant  13b8d24d  01:25:17.852  明天晴，26℃。
  ▶ #4  user       521e5e77  01:25:17.853  顺便看看后天呢？
    #5  DEMO.PROGRESS  5413a85b  01:25:17.853  {percent=50, step=write}
    #6  assistant  7b08e64a  01:25:17.853  后天多云，22℃。
  ▶ #7  user       da33fef1  01:25:17.853  两条合成一句。
    #8  DEMO.PROGRESS  15a51feb  01:25:17.853  {percent=80, step=write}
    #9  assistant  c22addfb  01:25:17.853  明天晴 26℃，后天多云 22℃，适合出门。
  active() 视图只有 6 条 MESSAGE：自定义事件不进 prompt、不参与压缩（它们不是对话）。
  eventTypes(DEMO.PROGRESS) → 3 条：#2 #5 #8（要用 eventTypes 从整份日志里读，视图里没有它们）

第二幕：状态 = 某类型最新的一条事件
  newest(DEMO.PROGRESS) → #8 {percent=80, step=write}
  日志只追加：要「改」状态，就再追加一条——旧的那条永远查得到「什么时候改的」。

第三幕：带版本号的追加——两个写者同时认领，只有一个成功
  两个写者都读到版本 v=9
  worker-A appendEvents(claim, 9) → true
  worker-B appendEvents(claim, 9) → false    日志已经变了（A 刚追加过）：B 得重新读、重新决定
  eventTypes(DEMO.CLAIM) → 1 条：{owner=worker-A}
  现在日志 10 条，版本 10（成功的批次只推进一次）。
```

```java
static final EventType PROGRESS = EventType.of("DEMO.PROGRESS");   // 大写、数字、下划线、点；用自己的前缀

sessions.appendEvent(SessionEvent.builder().sessionId(id).type(PROGRESS)
        .payload("step", "research").payload("percent", 20).build());
List<SessionEvent> progress = sessions.getEvents(id, EventFilter.builder().eventTypes(Set.of(PROGRESS)).build());

// 状态 = 某类型最新的一条；改状态 = 带版本号再追加一条
long version = sessions.getEventVersion(id);
boolean won = sessions.appendEvents(id, List.of(claim), version);   // 版本对不上 → false，什么都没写
```

**实现要点：**
- 自定义事件**永远不进视图**：`EventFilter.active()` 只选 `MESSAGE` 事件，所以它们不进 prompt、也不被压缩覆盖；
  要读它们用 `eventTypes(..)` 从整份日志里读（官方：不要从视图里读运行状态）。
- 日志只追加，所以「状态」不是一个会被改写的字段，而是**某类型最新的一条事件**：`eventTypes(TYPE).lastN(1)`。
- 多个写者同时改状态时用 `appendEvents(id, events, expectedVersion)`：先 `getEventVersion`，再读状态、做决定，最后带版本写；
  版本对不上返回 `false`（不是异常），调用方重新读、重新决定。任何追加（含 advisor 存的消息、一次压缩）都会推进版本，
  所以重试要有上限。官方还提醒：这段逻辑要跑在事务之外（JDBC 仓库会参与应用事务）。
- 事件名必须匹配 `[A-Z][A-Z0-9_.]*`、不超过 64 字符；用自己的前缀（如 `DEMO.` / `ACME.`）免得与框架将来的类型撞名。
- 行为由单测钉住：`SessionCustomEventDemoTest`。Extension Points 页的后三节（advisor 包在会话 advisor 外面、装饰
  `SessionService`、自定义仓库）见[官方文档](https://docs.spring.io/spring-ai/reference/api/session/extending.html)。

## 延伸：带摘要的压缩 / 系统提示词为什么被拒绝

两段都不进示例正文，免得冲淡主认知。数字取自单测 `SessionMemoryExtrasTest`、`SessionBasicsDemoTest`（不需要 API key）。

**给压缩配一个摘要器**：被覆盖的回合不是凭空消失，而是由模型浓缩成一条摘要留在视图里——code-tui 的自动压缩就是这么做的。

```java
List<Advisor> advisors = SessionAdvisors.builder(sessions)
        .compaction(new TurnCountTrigger(2), WindowCompactionStrategy.builder().lastTurns(1)
                .summarizer(ChatModelSummarizer.builder(chatModel).build()).build())
        .build();
```

3 轮之后：日志 9 条 = 6 条对话 + 1 条边界 + 2 条 `synthetic` 事件（一条是摘要用的提示词「shadow prompt」，一条是摘要正文）；
视图 4 条 = 摘要回合 + 保留的那个回合（摘要回合在前，边界点名它们）。摘要多一次模型调用；`asyncCompaction(true)` 可让它在
回复返回之后再跑。摘要器的入参出参、失败回退见[官方 Compaction 页](https://docs.spring.io/spring-ai/reference/api/session/compaction.html)。

**系统提示词为什么被拒绝**（示例 3 的「试一试」）：系统提示词是**配置**——作者是部署它的开发者、随应用版本走、对每个会话都一样、
在模型 API 里也是独立的输入（Anthropic `system` / Gemini `system_instruction` / OpenAI `instructions`），不是对话的一部分。
存进会话会带来一堆已知问题：应用升级后过期、与每次请求再发一遍重复、被压缩或摘要掉、改写历史破坏 prompt 缓存。所以
`DefaultSessionService` 默认拒绝存 `SystemMessage`：

```java
sessions.appendMessage(id, new SystemMessage("You are a helpful assistant."));
// → IllegalArgumentException: Storing a SystemMessage in session '…' is disabled. System prompts are configuration: …
```

确实需要存（比如会话由一个服务创建、另一个不知道其设置的服务续跑）时显式开启，并记住「最新一条生效、之前的在下次压缩时离开视图、
永远排在视图最前、不参与摘要、token 预算先扣它」：

```java
SessionService sessions = DefaultSessionService.builder()
        .sessionRepository(InMemorySessionRepository.builder().build())
        .allowSystemMessages(true)        // 或 spring.ai.session.allow-system-messages=true
        .build();
```

## 示例 10 详解：Advisor 顺序（ChatMemory，已弃用）

> **已弃用**：`MessageChatMemoryAdvisor` 在 2.1.0 已标弃用（3.0 移除）。而且下面的结论**只对 ChatMemory 成立**——
> 它的继任者 `SessionMemoryAdvisor` 默认就在工具循环内侧，会话日志一定会记下工具调用与工具结果，
> 「模型看到什么」改由视图控制，见示例 6。本节保留供读旧代码。

Spring AI **2.0 已移除 ChatModel 内部的工具执行**（1.x 时工具循环在 ChatModel 内部完成），
现在工具调用统一由 `ToolCallingAdvisor` 在 **advisor 链**里完成——只要用 `.tools(...)` 注册了工具，
`ChatClient` 就会自动注册一个 `ToolCallingAdvisor`（最多一个）。既然工具循环在 advisor 链里，
记忆 advisor 能否"看见"每一轮工具调用，就取决于两者的 `getOrder()`（**order 越小越靠外层**）：

| 顺序 | 记忆位置 | 工具调用中间消息是否入记忆 | 适用场景 |
|------|---------|--------------------------|---------|
| 记忆 order < 工具 order（**默认**） | 外层，包住整个工具循环 | **否**，只记"提问 + 最终回答" | 想要干净精简的对话历史 |
| 记忆 order > 工具 order | 内层，处于工具循环之内 | **是**，连"请求调用工具/工具返回"都记下 | 想持久化完整工具轨迹（审计/调试/复盘） |

运行该示例会用同一个问题分别跑两种顺序，并打印各自记忆里实际存了几条消息——
默认顺序存 2 条，反转顺序存 6 条，一跑便知。参考官方文档
[Recursive Advisors / ToolCallingAdvisor](https://docs.spring.io/spring-ai/reference/api/advisors-recursive.html#toolcallingadvisor)。

## 示例 11 详解：工具搜索 / 动态工具发现（ToolSearchToolCallingAdvisor）

工具一多，传统做法把**所有**工具定义一次性发给模型，既费 token 又容易选错。
`ToolSearchToolCallingAdvisor` 改为「按需发现（progressive tool disclosure）」：

1. 启动时把你注册的全部工具建立**索引**，但不直接暴露给模型；
2. 只给模型一个内置元工具 `toolSearchTool`，让它用自然语言**搜索**所需工具；
3. 把搜到的工具**注入**后，模型再真正调用。

示例注册了 9 个工具（请假/会议室/快递/翻译/乘法/时间/天气…），只问一个“年假”问题。
为了把**完整交互过程**看清楚，示例自带一个小型 `RoundLoggingAdvisor`，按“轮次”整齐打印
（用 `System.out`，不走日志框架，所以没有 `DEBUG ... -` 前缀、不会与其它输出错乱）。真实运行片段：

```
📇 已为本次会话建立工具索引，共 9 个工具（但不会全部发给模型）
  ┌─ 第 1 轮 ──────────────
  │ ↗ 本轮模型可用工具: toolSearchTool                       ← 一开始只给“搜索工具”
  │ ↘ 模型决定: 请求调用工具 → toolSearchTool({"arg0":"查询员工年假余额 张三", ...})
  └────────────────────────
  │ 🔎 模型搜索工具: query="查询员工年假余额 张三" → 命中 []   ← regex 没匹配上
  ┌─ 第 2 轮 ──────────────
  │ ↗ 本轮模型可用工具: toolSearchTool
  │ ↘ 模型决定: 请求调用工具 → toolSearchTool({"arg0":"年假 查询 员工 假期余额", ...})  ← 模型自己换词重试
  └────────────────────────
  │ 🔎 模型搜索工具: query="年假 查询 员工 假期余额" → 命中 [queryAnnualLeave, ...]
  ┌─ 第 3 轮 ──────────────
  │ ↗ 本轮模型可用工具: queryAnnualLeave, checkMeetingRoom, ...  ← 命中的工具被注入进来
  │ ↘ 模型决定: 请求调用工具 → queryAnnualLeave({"arg0":"张三"})
  └────────────────────────
  ┌─ 第 4 轮 ──────────────
  │ ↘ 模型决定: 直接回答 → 张三当前剩余年假为 7 天。
  └────────────────────────
```

可见第 1 轮模型手里**只有** `toolSearchTool`（其余 8 个工具没发给它），搜索命中后工具才被注入——
这正是“按需发现”省 token 的原理。（顺带还能看到：regex 索引第一次没命中时，模型会**自己换关键词重试**，
这也是为什么生产环境常改用 **vector 语义索引**，对自然语言更鲁棒。）

**实现要点：**
- 依赖：`spring-ai-tool-search-advisor`（提供 advisor）+ `spring-ai-tool-search-tool`（提供 `ToolIndex`）。
- 索引实现三选一：**regex**（本示例用，关键词匹配，零额外依赖）、**lucene**、**vector**（语义检索，需向量模型）。
- `LoggingToolIndex` 装饰器包住 `RegexToolIndex`，打印每次工具搜索（🔎 行）。
- `RoundLoggingAdvisor` 是示例自带的一个简单 `CallAdvisor`，放在工具搜索 advisor 的**内层**（order 更大）
  才能拦截到循环里每一轮；用 `System.out` 打印，输出整齐、无日志前缀。
- 参考官方文档
  [Tool Calling / Tool Search Tool](https://docs.spring.io/spring-ai/reference/api/tools/tool-search-tool.html)。

## 示例 12 详解：Skill 技能（SkillsTool）

> 依赖第三方社区库 `org.springaicommunity:spring-ai-agent-utils`（针对 Spring AI 2.0），
> 官方文档：<https://spring-ai-community.github.io/spring-ai-agent-utils/v0.13.0/tools/SkillsTool>。

**什么是 Skill？** 一个含 `SKILL.md` 的文件夹。`SKILL.md` = 「YAML frontmatter（`name` + `description`）」+「正文指令」，
是一份**可复用的“操作说明书 / 领域知识模块”**。本示例的 `skills/git-commit-message/SKILL.md` 封装了
“如何按 Conventional Commits 规范写 git 提交信息”的完整规则。

**和普通 `@Tool` 工具的区别：** 普通工具执行 Java 代码返回数据；Skill 工具本质是**按需把一大段指令/提示词注入对话**。
模型平时只看到技能的简短 `name + description`（很省 token）；当它判断某技能有用时，调用名为 `Skill` 的工具、
**只传技能名**，工具便返回该 `SKILL.md` 的**完整正文**；模型读到详细指令后再产出结果——一种“渐进式披露
（progressive disclosure）”的提示词工程。

运行该示例（菜单 12），完整执行过程清晰可见：

```
🧰 已加载技能工具: Skill（模型一开始只能看到各技能的【名字+描述】，看不到正文，很省 token）

问：帮我给这次改动写一条规范的 git 提交信息：给登录接口加了图形验证码……

  ┌─ 第 1 轮 ──────────────
  │ ↗ 本轮模型可用工具: Skill
  │ ↘ 模型决定: 请求调用工具 → Skill({"command": "git-commit-message"})   ← 只凭描述就决定调用该技能
  └────────────────────────
  │ 🛠 技能工具被调用，入参: {"command": "git-commit-message"}
  │ 📜 技能返回内容（SKILL.md 正文，节选）:                                  ← 此刻才注入详细指令
  │     Base directory for this skill: .../skills/git-commit-message
  │     # 规范化 Git 提交信息  ...（Conventional Commits 规则全文）
  ┌─ 第 2 轮 ──────────────
  │ ↘ 模型决定: 直接回答 → feat(login): 登录接口增加图形验证码 ...          ← 读完指令后按规范作答
  └────────────────────────
```

**实现要点：**
- 依赖：`org.springaicommunity:spring-ai-agent-utils:0.13.0`。
- `SkillsTool.builder().addSkillsDirectory("…/skills").build()` 返回一个 `ToolCallback`（工具名固定为 `Skill`）。
  它用 `Files.walk` 在**文件系统**上递归查找 `SKILL.md`，所以技能目录要在运行时真实存在于磁盘
  （示例的 `resolveSkillsDir()` 会依次尝试仓库根目录 / 模块目录等候选路径）。
- `LoggingSkillCallback` 装饰器包住该 `ToolCallback`，打印技能的**入参**与**返回正文**。
- `RoundLoggingAdvisor`（同示例 11）按轮次打印交互，放在工具循环**内层**（order 更大）才能拦到每一轮。

## 示例 13 详解：TodoWrite 任务清单（TodoWriteTool）

> 依赖第三方社区库 `org.springaicommunity:spring-ai-agent-utils`（针对 Spring AI 2.0），
> 官方文档：<https://spring-ai-community.github.io/spring-ai-agent-utils/latest-snapshot/tools/TodoWriteTool/>。

`TodoWriteTool` 是给 Agent 自己用的“任务进度板”，不是业务系统里的待办事项存储。当用户给出一个复杂目标时，
模型可以先调用名为 `TodoWrite` 的工具，把任务拆成结构化清单；执行过程中再不断更新状态，让人能看见
Agent 当前在做哪一步、完成了多少。

Todo 项只有 3 种状态：

| 状态 | 含义 |
|------|------|
| `pending` | 还没开始 |
| `in_progress` | 正在处理 |
| `completed` | 已完成 |

工具会校验每次提交的清单：任务内容不能为空，`activeForm` 不能为空，状态必须合法，并且**同一时间最多只能有一个
`in_progress`**。这能防止模型把多个步骤同时标成“正在做”，让进度展示更可信。

运行该示例（菜单 13）时，在真实终端里会看到一个固定刷新的控制台面板。模型第一次确认任务后，
任务行会稳定显示；后续 TodoWrite 更新只改变状态符号和进度数字，不再每次追加整段日志把屏幕顶走：

```
TodoWrite 任务进度
任务: 请帮我组织一个小型开发计划：为在线商城增加优惠券功能……
进度: 0/4 (0%)

任务清单
  [>] 拆解优惠券功能需求
  [ ] 设计数据模型和接口
  [ ] 编写测试点
  [ ] 整理发布注意事项

模型交互
  当前轮次: 1
  可用工具: TodoWrite
  状态: 已收到模型响应
  大模型返回: (无文本，见工具调用请求)
  工具调用请求: TodoWrite({"todos":[...]})
  最近工具: TodoWrite 返回: Todos have been modified successfully...
```

下一次刷新时仍是同一个面板，只改状态：

```
TodoWrite 任务进度
任务: 请帮我组织一个小型开发计划：为在线商城增加优惠券功能……
进度: 1/4 (25%)

任务清单
  [✓] 拆解优惠券功能需求
  [>] 设计数据模型和接口
  [ ] 编写测试点
  [ ] 整理发布注意事项

模型交互
  当前轮次: 2
  可用工具: TodoWrite
  状态: 已收到模型响应
  大模型返回: 我会继续更新任务状态。
  工具调用请求: TodoWrite({"todos":[...]})
  最近工具: TodoWrite 入参: {"todos":[...]}
```

**实现要点：**
- 依赖 `org.springaicommunity:spring-ai-agent-utils:0.13.0`（与仓库统一，父 pom 管理）。
- 控制台动画使用 `org.jline:jline-terminal` 的 `Display`。它会保留上一帧和下一帧，利用光标移动、
  局部清行等终端能力增量刷新，不再手写 `clear screen` 整屏重画；非交互环境会退回普通文本输出。
- `TodoWriteTool.builder().todoEventHandler(...).build()` 创建一个普通工具对象，像 `@Tool` 工具一样传给
  `.tools(todoWriteTool)`。
- `todoEventHandler` 会在模型每次调用 `TodoWrite` 后收到完整任务清单；本示例把它交给 `ConsoleDashboard`
  原地刷新状态，上游 Spring Boot 示例则可以把它发布成事件、推给 WebSocket 或 UI。
- `RoundLoggingAdvisor` 更新面板里的当前轮次、可用工具、大模型返回文本和工具调用请求；`LoggingTodoWriteTool`
  包住真正的 TodoWrite callback，更新“最近工具”摘要。两者都不再不停追加日志。
- 示例显式注册 `ToolCallingAdvisor`，并搭配 `MessageChatMemoryAdvisor`，让工具循环中的多轮 Todo 更新
  能持续使用同一段上下文。

## 工具是怎么定义的

见 `tools/` 目录：在普通类的方法上加 `@Tool(description=...)`、参数加 `@ToolParam(description=...)`，
description 就是给模型看的“说明书”，模型据此决定**何时调用、传什么参数**。注意：工具机制不依赖 Spring 容器，
普通对象 `new` 出来传给 `.tools(...)` 即可。

- `DateTimeTools`：获取当前时间、计算日期差
- `WeatherTools`：查询天气（演示用，返回假数据）
- `OfficeTools`：一组数量较多的办公类工具（请假/会议室/快递/翻译/乘法），用于示例 11 的工具搜索

## MCP 去哪了？

MCP 客户端配置较重（需外部 Server），用 Spring Boot starter 几行配置就能搞定，因此**迁到了
`springai-boot-demo`**，在那里演示更合适。



