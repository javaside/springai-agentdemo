# springai-agent-demo —— Spring AI 智能体能力（原始 API · 纯 Java）

**不依赖 Spring Boot**，用 Spring AI 原始库演示智能体能力。`ChatClient` 等对象同样在
`AgentDemoApplication.main` 里手动创建。

## 运行

```bash
export DEEPSEEK_API_KEY=你的key          # 示例 7 不调模型，没有 key 也能跑
mvn -pl springai-agent-demo -am package
java -jar springai-agent-demo/target/springai-agent-demo.jar
```

## 示例清单

| 菜单项 | 示例 | 关键类 | 你将学到 |
|------|------|--------|---------|
| 1 | 工具调用 | `ToolCallingDemo` | 用 `@Tool` 定义方法、`tools(...)` 注册，让模型按需调用 Java 代码 |
| 2 | 对话记忆（ChatMemory，已弃用） | `ChatMemoryDemo` | 用 `MessageWindowChatMemory` + `MessageChatMemoryAdvisor` 实现多轮记忆；留着是为了读旧代码、与示例 3 对照 |
| 3 | 会话记忆：三步接入 | `SessionMemoryDemo` | 建会话服务 → 挂 advisor → 每次请求带会话 id，三步让 `ChatClient` 记住上下文 |
| 4 | 会话记忆：只带最近 N 条 | `SessionWindowDemo` | 聊久了 token 越来越多：一行配置让模型每次只带最近 N 条历史，历史一条不丢 |
| 5 | 会话压缩：自动缩小上下文 | `SessionCompactionDemo` | 上下文快撑爆时自动压缩：旧回合离开模型视野，仍在会话里 |
| 6 | 会话召回：找回被压缩的内容 | `SessionRecallDemo` | 把会话搜索工具注册给模型，它自己把被压缩的内容搜回来 |
| 7 | 进阶：直接用 SessionService（不需要 key） | `SessionBasicsDemo` | 不调模型，自己建会话、追加事件（含自定义事件）、读回来——看懂会话里到底存了什么 |
| 8 | 多步 Agent | `MultiStepAgentDemo` | 模型自动规划并连续调用多个工具完成一个任务 |
| 9 | Advisor 顺序（ChatMemory，已弃用） | `ToolMemoryAdvisorDemo` | `ToolCallingAdvisor` 配合 `MessageChatMemoryAdvisor`，演示两者**顺序**决定工具调用的中间消息是否进入记忆（只对 ChatMemory 成立） |
| 10 | 工具搜索 | `ToolSearchDemo` | `ToolSearchToolCallingAdvisor` 实现"按需发现工具"，工具很多时省 token |
| 11 | Skill 技能 | `SkillToolDemo` | 第三方 `spring-ai-agent-utils` 的 `SkillsTool`：把"可复用的领域指令"按需注入对话 |
| 12 | TodoWrite 任务清单 | `TodoWriteToolDemo` | 第三方 `spring-ai-agent-utils` 的 `TodoWriteTool`：让 Agent 显式维护任务列表并实时展示进度 |

> Spring AI 2.1.0 起 `ChatMemory`、`MessageWindowChatMemory`、`MessageChatMemoryAdvisor` 都已标弃用（3.0 移除），
> 官方继任者是**会话记忆（Session Memory）**。示例 2、9 保留旧写法是为了对照，新项目请用示例 3–7 的写法。
> 会话示例只多两个依赖：`spring-ai-session` 与 `spring-ai-session-advisor`（都不依赖 Spring Boot，版本走 `spring-ai-bom`）。

## 会话（Session）课程：示例 3–7

这门课以「用」为主线：第 3 课三步接入，之后每遇到一个问题，就在第 3 课的基础上多加一两行配置。
每课的代码只含用法本身，照着抄就能用。

| 课 | 遇到的问题 | 比第 3 课多出的代码 | 调模型 | 官方页 |
|---|---|---|---|---|
| 3 | 让 `ChatClient` 记住上下文 | 建会话服务 → `SessionAdvisors.builder(sessions).build()` → 每次请求带会话 id | 是 | [ChatClient Integration](https://docs.spring.io/spring-ai/reference/api/session/chat-client.html) |
| 4 | 聊久了 token 越来越多 | `.memory(m -> m.eventFilter(EventFilter.active().toBuilder().lastN(4).build()))` | 是 | [Event Filtering](https://docs.spring.io/spring-ai/reference/api/session/event-filter.html) |
| 5 | 上下文快撑爆了 | `.compaction(new TurnCountTrigger(3), WindowCompactionStrategy.builder().lastTurns(2).build())` | 是 | [Compaction](https://docs.spring.io/spring-ai/reference/api/session/compaction.html) |
| 6 | 压缩掉的还想找回来 | `.sessionIdInToolContext(true)` + `.tools(SessionRecallTools.builder(sessions).build())` | 是 | [Recall](https://docs.spring.io/spring-ai/reference/api/session/recall.html) |
| 7 | 想知道会话里到底存了什么 | 直接用 `SessionService`：`create` → `appendMessage` / `appendEvent` → `getEvents` | 否 | [Concepts](https://docs.spring.io/spring-ai/reference/api/session/concepts.html) |

落库（官方 [JDBC Repository](https://docs.spring.io/spring-ai/reference/api/session/jdbc.html) 页）在 `springai-boot-demo` 的「会话落库」示例里讲。

## 示例 3 详解：会话记忆——三步接入

大模型本身无状态，多轮对话要把历史一起发给它。会话（Session）替你存历史、发请求时自动拼上，只需要三步：

```java
// ① 会话服务：会话存在这里。内存仓库，进程退出即丢（落库见 springai-boot-demo 示例 4）
SessionService sessions = DefaultSessionService.builder()
        .sessionRepository(InMemorySessionRepository.builder().build())
        .build();
// ② advisor：发请求前把历史拼进 prompt，收到回答后把问答存进会话
List<Advisor> advisors = SessionAdvisors.builder(sessions).build();
// ③ 会话 id：同一个 id 就是同一段记忆；不同用户用不同 id
String sessionId = "user-1";

// 每个请求都要带这两样：advisor 和会话 id（下面每课都这么问）
private String ask(List<Advisor> advisors, String sessionId, String question) {
    return chatClient.prompt().user(question)
            .advisors(advisors)
            .advisors(SessionAdvisors.session(sessionId))
            .call().content();
}

ask(advisors, sessionId, "我最喜欢的编程语言是 Java，请记住。");
ask(advisors, sessionId, "我刚才说我最喜欢的编程语言是什么？");

// 会话里存了什么：一问一答各是一条事件（事件 = 一条消息 + id + 时间戳）
sessions.getEvents(sessionId, EventFilter.all())
        .forEach(e -> System.out.println("  " + e.getMessageType() + "  " + e.getMessage().getText()));
```

真实运行片段（DeepSeek，节选——回答只保留第一句）：

```
问：我最喜欢的编程语言是 Java，请记住。
答：好的，我记住了：你最喜欢的编程语言是 **Java**。……

问：我刚才说我最喜欢的编程语言是什么？
答：你刚才说的是 **Java**。……

  USER  我最喜欢的编程语言是 Java，请记住。
  ASSISTANT  好的，我记住了：你最喜欢的编程语言是 **Java**。……
  USER  我刚才说我最喜欢的编程语言是什么？
  ASSISTANT  你刚才说的是 **Java**。……
```

**要点：**
- 会话 id 自己定：一个用户一个 id、一个订单一个 id 都行；不同 id 之间互相看不到历史。
- 内存仓库重启即丢，要落盘见 `springai-boot-demo` 示例 4（JDBC 仓库，starter 自动配置）。
- 行为由单测钉住（不需要 key）：`SessionMemoryDemoTest`。

## 示例 4 详解：会话记忆——只带最近 N 条

聊久了历史越来越长，每次请求的 token 也越来越多。让模型每次只带最近 N 条历史，历史本身一条不丢：

```java
SessionService sessions = DefaultSessionService.builder()
        .sessionRepository(InMemorySessionRepository.builder().build())
        .build();
// 比第 3 课只多这两行：每次请求只带最近 4 条历史（演示用小数字，实际按 token 预算调大）
EventFilter last4 = EventFilter.active().toBuilder().lastN(4).build();
List<Advisor> advisors = SessionAdvisors.builder(sessions)
        .memory(memory -> memory.eventFilter(last4))
        .build();

// 连聊 5 轮，每轮提问前先看一眼 advisor 马上要带给模型的历史有几条
for (int i = 1; i <= 5; i++) {
    System.out.println("模型拿到历史 " + sessions.getEvents(sessionId, last4).size() + " 条");
    ask(advisors, sessionId, "请记住：这是第 " + i + " 件事。");   // ask 同第 3 课
}
```

真实运行片段（节选——回答只保留第一句，事件列表只留头尾）：

```
第 1 轮  模型拿到历史 0 条
        答：好的，我记下了：这是本次对话里的「第 1 件事」。……
第 2 轮  模型拿到历史 2 条
        答：好的，也记下了：这是「第 2 件事」。……
第 3 轮  模型拿到历史 4 条
        答：好的，已记下：这是「第 3 件事」。……
……
会话里的全部事件（10 条，一条没丢）：
  USER  请记住：这是第 1 件事。
  …
  ASSISTANT  好的，已记下：「第 5 件事」。……
```

**要点：**
- `lastN(n)` 的 n 是下限不是上限：窗口落在回合中间时会向前扩到回合起点，所以不会把「调用工具」和「工具结果」拆开。
- 日志一条不少，只是 prompt 变短了；想真正缩小模型看到的历史，那是压缩（示例 5）的事。
- 行为由单测钉住：`SessionWindowDemoTest`（模型每次拿到 1、3、5、5、5 条消息）。

## 示例 5 详解：会话压缩——自动缩小上下文

上下文快撑爆时，让旧的回合自动离开模型视野：

```java
List<Advisor> advisors = SessionAdvisors.builder(sessions)
        // 比第 3 课只多这两行：模型可见的回合超过 3 个就压缩，压缩后只留最近 2 个回合（演示用小数字）
        .compaction(new TurnCountTrigger(3), WindowCompactionStrategy.builder().lastTurns(2).build())
        .build();

// 连聊 5 轮，每轮请它记住一件事；每轮结束看一眼：会话里存了几条、模型能看到几条
for (String fact : FACTS) {
    ask(advisors, sessionId, "请记住：" + fact);   // ask 同第 3 课
    System.out.println("会话里 " + sessions.getEvents(sessionId, EventFilter.all()).size()
            + " 条，模型可见 " + sessions.getEvents(sessionId, EventFilter.active()).size() + " 条");
}
```

真实运行片段（节选——回答只保留第一句）：

```
第 1 轮后：会话里 2 条，模型可见 2 条
第 2 轮后：会话里 4 条，模型可见 4 条
第 3 轮后：会话里 6 条，模型可见 6 条
第 4 轮后：会话里 9 条，模型可见 4 条      ← 触发压缩：会话多 1 条压缩边界，可见部分缩回最近 2 个回合
第 5 轮后：会话里 11 条，模型可见 6 条

压缩后模型能看到的历史：
  USER  请记住：我周末喜欢爬山。
  ASSISTANT  好的，记住了：你周末喜欢爬山。……
  USER  请记住：我最近在学 Rust。
  ASSISTANT  好的，记住了：你最近在学 Rust。……
  USER  请记住：我最喜欢的编程语言是 Java。
  ASSISTANT  好的，记住了：你最喜欢的编程语言是 Java。……
```

**要点：**
- 「模型可见」就是 `EventFilter.active()`：下次请求会带给模型的历史。被压缩的内容仍在会话里，示例 6 能找回来。
- 触发条件与保留窗口都按**回合**数计（一个回合 = 一条用户消息及其后的全部内容，含工具调用）。
- 行为由单测钉住：`SessionCompactionDemoTest`。

**延伸：配一个摘要器。** 默认压缩是把旧回合直接移出视野；配了摘要器，被压缩的回合会由模型浓缩成一条摘要留在可见部分：

```java
List<Advisor> advisors = SessionAdvisors.builder(sessions)
        .compaction(new TurnCountTrigger(2), WindowCompactionStrategy.builder().lastTurns(1)
                .summarizer(ChatModelSummarizer.builder(chatModel).build()).build())
        .build();
```

代价是多一次模型调用。数字由 `SessionMemoryExtrasTest` 钉住（不需要 key）。

## 示例 6 详解：会话召回——找回被压缩的内容

被压缩掉的内容还在会话里。Spring AI 自带一个会话搜索工具（`conversation_search`），注册给模型，它就能自己搜回来：

```java
List<Advisor> advisors = SessionAdvisors.builder(sessions)
        .compaction(new TurnCountTrigger(3), WindowCompactionStrategy.builder().lastTurns(2).build())  // 同第 5 课
        // 比第 5 课只多这一行：把会话 id 放进工具上下文，搜索工具才知道该搜哪个会话
        .sessionIdInToolContext(true)
        .build();

// 前 4 轮：第 1 轮记住暗号，再聊 3 轮闲话——第 4 轮后触发压缩，暗号离开可见范围（ask 同第 3 课）
// 第 5 轮：只多一个 .tools(..)，把搜索工具注册给模型
chatClient.prompt().user("我最早告诉你的项目暗号是什么？（看不到的话用会话搜索工具查）")
        .advisors(advisors).advisors(SessionAdvisors.session(sessionId))
        .tools(SessionRecallTools.builder(sessions).build())
        .call().content();
```

真实运行片段：

```
第 4 轮后：会话里 9 条，模型可见 4 条——暗号已不在可见范围。

问：我最早告诉你的项目暗号是什么？（看不到的话用会话搜索工具查）
答：你最早告诉我的项目暗号是 **『海棠』**。

原话是：“请记住：我的项目暗号是『海棠』。”当时回复说已经记住了，对话中会用它来指代你的项目。

第 5 轮后：会话里 13 条，模型可见 8 条——暗号是搜索工具从会话里找回来的，旧内容并没有回到可见范围。
```

**要点：**
- `.sessionIdInToolContext(true)` 不能省：搜索工具靠它拿到会话 id，省了模型一调工具就报 `ToolContext is required`（单测有负向用例）。
- 搜回来的是一段摘录，只进这一轮的 prompt；旧内容不会因此回到可见范围。
- 行为由单测钉住：`SessionRecallDemoTest`。

## 示例 7 详解：进阶——直接用 SessionService（不调模型）

前四课的存与读都是 advisor 代劳的。这一课自己动手做一遍，就知道会话里到底存了什么：

```java
static final EventType PROGRESS = EventType.of("DEMO.PROGRESS");   // 类字段：自己的事件类型，名字大写、带前缀

SessionService sessions = DefaultSessionService.builder()
        .sessionRepository(InMemorySessionRepository.builder().build())
        .build();
String sessionId = "order-1001";

// ① 建会话（第 3 课里是 advisor 替你做的）
sessions.create(CreateSessionRequest.builder().id(sessionId).build());
// ② 追加事件：一条消息就是一个事件；也可以追加自己类型的事件，数据放 payload
sessions.appendMessage(sessionId, UserMessage.builder().text("帮我查一下明天的天气。").build());
sessions.appendEvent(SessionEvent.builder().sessionId(sessionId).type(PROGRESS)
        .payload("step", "research").payload("percent", 20).build());
sessions.appendMessage(sessionId, AssistantMessage.builder().content("明天晴，26℃。").build());
sessions.appendEvent(SessionEvent.builder().sessionId(sessionId).type(PROGRESS)
        .payload("step", "done").payload("percent", 100).build());
// ③ 读回来：整份日志；或只要某一种事件（自己类型的事件不进 prompt，要用 eventTypes 从整份日志里读）
for (SessionEvent e : sessions.getEvents(sessionId, EventFilter.all())) {
    System.out.println(e.hasMessage() ? e.getMessageType() + "  " + e.getMessage().getText()
            : e.getType() + "  " + e.getPayload());
}
sessions.getEvents(sessionId, EventFilter.builder().eventTypes(Set.of(PROGRESS)).build())
        .forEach(e -> System.out.println(e.getPayload()));
```

真实运行片段：

```
会话 order-1001 的全部事件：
  USER  帮我查一下明天的天气。
  DEMO.PROGRESS  {percent=20, step=research}
  ASSISTANT  明天晴，26℃。
  DEMO.PROGRESS  {percent=100, step=done}

只看进度事件：
  {percent=20, step=research}
  {percent=100, step=done}
```

**要点：**
- 自己类型的事件不进 prompt、也不参与压缩；要用 `eventTypes(..)` 从整份日志里读。
- 想知道「现在进行到哪了」就取某类型的最后一条：日志只追加，要改状态就再追加一条。
- 行为由单测钉住（不需要 key）：`SessionBasicsDemoTest`。

## 示例 9 详解：Advisor 顺序（ChatMemory，已弃用）

> **已弃用**：`MessageChatMemoryAdvisor` 在 2.1.0 已标弃用（3.0 移除）。而且下面的结论**只对 ChatMemory 成立**——
> 它的继任者 `SessionMemoryAdvisor` 默认就在工具循环内侧，会话日志一定会记下工具调用与工具结果，
> 「模型看到什么」改由视图控制，见示例 5。本节保留供读旧代码。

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

## 示例 10 详解：工具搜索 / 动态工具发现（ToolSearchToolCallingAdvisor）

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

## 示例 11 详解：Skill 技能（SkillsTool）

> 依赖第三方社区库 `org.springaicommunity:spring-ai-agent-utils`（针对 Spring AI 2.0），
> 官方文档：<https://spring-ai-community.github.io/spring-ai-agent-utils/v0.13.0/tools/SkillsTool>。

**什么是 Skill？** 一个含 `SKILL.md` 的文件夹。`SKILL.md` = 「YAML frontmatter（`name` + `description`）」+「正文指令」，
是一份**可复用的“操作说明书 / 领域知识模块”**。本示例的 `skills/git-commit-message/SKILL.md` 封装了
“如何按 Conventional Commits 规范写 git 提交信息”的完整规则。

**和普通 `@Tool` 工具的区别：** 普通工具执行 Java 代码返回数据；Skill 工具本质是**按需把一大段指令/提示词注入对话**。
模型平时只看到技能的简短 `name + description`（很省 token）；当它判断某技能有用时，调用名为 `Skill` 的工具、
**只传技能名**，工具便返回该 `SKILL.md` 的**完整正文**；模型读到详细指令后再产出结果——一种“渐进式披露
（progressive disclosure）”的提示词工程。

运行该示例（菜单 11），完整执行过程清晰可见：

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
- `RoundLoggingAdvisor`（同示例 10）按轮次打印交互，放在工具循环**内层**（order 更大）才能拦到每一轮。

## 示例 12 详解：TodoWrite 任务清单（TodoWriteTool）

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

运行该示例（菜单 12）时，在真实终端里会看到一个固定刷新的控制台面板。模型第一次确认任务后，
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
- `OfficeTools`：一组数量较多的办公类工具（请假/会议室/快递/翻译/乘法），用于示例 10 的工具搜索

## MCP 去哪了？

MCP 客户端配置较重（需外部 Server），用 Spring Boot starter 几行配置就能搞定，因此**迁到了
`springai-boot-demo`**，在那里演示更合适。
