# 会话课程瘦身：以「怎么用」为主线（设计稿）

- 日期：2026-12-15
- 分支：`feature/session-course-simplify`
- 状态：2026-12-15 用户口头定方向（「写那么复杂新手根本看不下去，基本的使用都讲不清楚」「代码写那么多，
  增加阅读障碍；简单的代码又能说明怎么使用；不要再去包装」「课程的目的是要教会怎么使用」），
  并在三个备选里选了「概念课缩成一课放最后」。
- 决策记录：**第 3 课改为三步接入**、**新增第 4 课「只带最近 N 条」**、**原会话基础 / 事件过滤 / 自定义事件三课
  合并为第 7 课「进阶」**、**删除 `SessionDemoSupport` 与所有过程数据 record**、**菜单 13 项变 12 项**——
  前两项与第四项为本人裁定，理由见 §4。

## 1. 意图与动机

2026-11-28 合入的会话课程（菜单 3–8）是对「看不懂」的回应：按官方文档页序排六课，前两课不调模型、
手工模拟对话来讲 Concepts 与 Event Filtering。用户 2026-12-15 的反馈是反方向的：**太复杂、读不下去，
连基本的使用都没讲清楚**。

读现状（`springai-agent-demo` 的 6 个示例类、7 个测试类、README 课程部分）得出四个具体病灶：

| 病灶 | 证据 |
|---|---|
| 基本用法被埋在第 5 课 | 真正的用法只有三步（建 `SessionService` → `SessionAdvisors.builder(sessions).build()` → 每次请求带会话 id），却排在菜单 5、README 第 177 行；前面两课是手工 `appendMessage` 模拟对话与七种读日志的读法 |
| 示例代码一半以上不是用法 | `SessionCompactionDemo` 188 行里用法只有 `compactingAdvisors` 6 行，其余是条数表、`renderLog`、`TurnStat` / `ToolTurnRun` record；`SessionRecallDemo` 245 行里 85 行是 `RoundLoggingAdvisor`；另有共用辅助类 `SessionDemoSupport` 104 行 |
| 测试靠「过程数据」才写得下去 | 每课都有 `play()` / `runTwoTurns()` / `read()` 等 static 方法返回 record，为的是让测试能断言——这是包装的主要来源 |
| README 每课塞满内部机制 | 课程部分约 430 行（README 第 36–467 行）：advisor 分工表、filter 的 `merge` 规则、边界 payload 字段、`arg0` 与 `-parameters`、harness、synthetic；每课再贴 15–30 行真机输出 |

用户定的口径：**课程只为「教会怎么用」服务**——每课一个使用场景 + 最少代码，概念只在解释那几行代码时
一句话带过，不写 helper 类、不返回过程数据、不做渲染函数。

## 2. 已核实的事实依据

### 2.1 API（全部来自本仓库现有代码与测试，未新增任何未用过的调用）

| 用法 | 出处 |
|---|---|
| `DefaultSessionService.builder().sessionRepository(InMemorySessionRepository.builder().build()).build()` | `SessionDemoSupport.newSessions()` L36–40 |
| `SessionAdvisors.builder(sessions).build()` + `.advisors(advisors).advisors(SessionAdvisors.session(id))` | `SessionDemoSupport.ask` L48–58 |
| `.memory(memory -> memory.eventFilter(EventFilter.active().toBuilder().lastN(4).build()))` | `SessionMemoryExtrasTest` L62–64 |
| `.compaction(new TurnCountTrigger(3), WindowCompactionStrategy.builder().lastTurns(2).build())` | `SessionCompactionDemo.compactingAdvisors` L118–124 |
| `.sessionIdInToolContext(true)` + `.tools(SessionRecallTools.builder(sessions).build())` | `SessionRecallDemo` L110–117、L141–142 |
| `.compaction(.., WindowCompactionStrategy.builder().lastTurns(1).summarizer(ChatModelSummarizer.builder(model).build()).build())` | `SessionMemoryExtrasTest` L35–38 |
| `sessions.create(CreateSessionRequest.builder().id(id).build())`、`appendMessage`、`appendEvent(SessionEvent.builder().sessionId().type().payload(k, v).build())`、`getEvents(id, EventFilter.builder().eventTypes(Set.of(type)).build())`、`EventType.of("DEMO.PROGRESS")` | `SessionCustomEventDemo` L38、L82–93、L113–118 |

### 2.2 测试数字（`ScriptedChatModel`，不需要 API key；均已在现有测试里钉住）

| 场景 | 模型每次收到的消息数 | 日志 / 可见条数 | 出处 |
|---|---|---|---|
| 两轮对话 | `[1, 3]` | 日志 4：USER, ASSISTANT, USER, ASSISTANT | `SessionMemoryDemoTest` L29–34 |
| `lastN(4)` 连聊 5 轮 | `[1, 3, 5, 5, 5]` | 日志 10，无 COMPACTION | `SessionMemoryExtrasTest` L71–77 |
| 压缩 (3, 2) 连聊 5 轮 | `[1, 3, 5, 7, 5]` | 第 4 轮后日志 9 / 可见 4，第 9 条是 COMPACTION；第 5 轮后日志 11 / 可见 6 | `SessionCompactionDemoTest` L56–59、L76–81 |
| 召回：4 轮 + 压缩 + 第 5 轮注册搜索工具 | `[1, 3, 5, 7, 5, 7]` | 日志 13 / 可见 8，回答含「海棠」 | `SessionRecallDemoTest` L57–60 |
| 摘要压缩 (2, 1) + `ChatModelSummarizer` | 主模型 `[1, 3, 5]`，摘要模型 `[2]` | 日志 9 = 6 条对话 + 1 边界 + 2 条 synthetic | `SessionMemoryExtrasTest` L45–56 |

### 2.3 课程编号的外部引用点（`grep` 实测）

- **不需要改**：`springai-boot-demo`（只引用自己的示例编号）、`springai-code-tui/docs`（无引用）、
  `CHANGELOG.md` / `docs/release-notes/v1.33.0.md` / `docs/superpowers/*`（历史记录）。
- **需要同步**：根 `README.md`（第 32、84–90、102–103 行）、`AGENTS.md`（模块表第②步）、
  `springai-agent-demo/README.md`（全文编号与课程部分）、各 `Demo` 的 `order()` 与 javadoc 里的
  「示例 N」（`ChatMemoryDemo` L19–20、`ToolMemoryAdvisorDemo` L17/L47、`MultiStepAgentDemo` L7、
  `ToolSearchDemo` L26、`SkillToolDemo` L22、`TodoWriteToolDemo` L33）、
  `AgentDemoApplication.demos` 与 `AgentDemoApplicationTest`（断言 1–13 的顺序与类名）。

### 2.4 本仓库既有约束

- 语言级别 17；agent-demo 编译没开 `-parameters`，`@Tool` 形参在 schema 里叫 `arg0`（只在测试拼工具入参时
  要按 schema 属性名，见 `SessionRecallDemoTest.recallArguments`）。
- 测试先红后绿；README 的「真实输出」必须真机跑出来（`DEEPSEEK_API_KEY` 从 `~/.secrets` 引环境变量，不落盘）。
- 不直接提交 `main`，开 `feature/` 分支，`--no-ff` 合并。

## 3. 目标 / 非目标 / 反目标

**目标**

1. 课程改为五课（菜单 3–7）：第 3 课三步接入；第 4–6 课每课 = 新手遇到的一个问题 + 在第 3 课基础上多加的
   一两行配置；第 7 课进阶、不调模型，直接用 `SessionService` 看懂会话里存了什么（含自定义事件）。
2. 示例代码只含用法本身：不写 helper 类、不返回过程数据 record、渲染函数不超过 10 行且只在非写不可的课出现。
3. README 课程部分重写：每课 = 一句目标 + 代码 + 精简输出（≤ 12 行）+ 要点（≤ 3 条）；内部机制全部删掉。
4. 菜单从 13 项变 12 项（原 9–13 顺延为 8–12），根 README、AGENTS.md、各 Demo 的编号同步。
5. 每课的可测行为用不需要 key 的单测钉住（跑 `run()` 后断言），先红后绿；真机输出真跑。

**非目标**

- 不改 `springai-boot-demo`、`springai-code-tui`；不动版本号 / CHANGELOG / release notes。
- 不迁移、不删除 `ChatMemoryDemo` / `ToolMemoryAdvisorDemo`（2026-11-25 用户已定）。
- 不开 `-parameters`。
- 不讲：两个 advisor 的内部分工、`EventFilter.merge`、压缩边界的 payload 字段、`appendEvents` 的版本号、
  `SystemMessage` 被拒绝的原因、Extension Points 后三节、JDBC 落库（boot-demo 已有）。

**反目标（做了即失败）**

- 任一课的 `run()` 超过 70 行，或出现 helper 类、返回过程数据的 record、超过 10 行的渲染函数。
- 课文里出现「视图由边界按 id 点名」「harness」「merge」「synthetic」「pinnedEventIds」这类内部术语。
- 某课用到前面课没出现过的 API：第 4 课才出现 `eventFilter`，第 5 课才出现 `compaction`，
  第 6 课才出现 `SessionRecallTools`，第 7 课才出现 `appendEvent` / `EventType.of`。
- README 的「真实输出」没真跑就写；单测没看到红就写绿。

## 4. 方案取舍

**课程结构：以用为主线，概念课缩成一课放最后**（用户在三个备选中选定）。被淘汰：
- **直接删掉概念课**——课程最短，但官方 Concepts / Extension Points 两页不再有对应示例。
- **保留概念课在前、只做精简**——仍是先概念后使用，与这次「基本用法先讲清」的方向相反。

**第 4 请新增「只带最近 N 条」而不并入第 3 课**（本人裁定）：它是新手第二个会撞上的问题（聊久了 token 越来越多），
解法只有一行配置，单独成课才能保持「一课一个问题一行配置」的节奏；并入第 3 课会让第一课多出一个概念。

**示例代码不再为测试返回过程数据**（本人裁定）：改为示例类持有一个包级可见的 `SessionService sessions` 字段，
`run()` 里创建；测试用 `ScriptedChatModel` 构造 `ChatClient`，跑 `demo.run()`，然后断言 `demo.sessions` 里的
日志与 `model.promptSizes()`。被淘汰：保留 `play()` / `runTwoTurns()` 等 static 方法 + record——这正是包装的来源；
把 `SessionService` 注入构造函数——`Demo` 在 `AgentDemoApplication` 里统一构造，改签名会波及其它示例。

**删除 `SessionDemoSupport`**（本人裁定）：`newSessions()` / `ask()` 并入各课（建会话服务 3 行、私有 `ask()` 5 行，
每课自己写一遍正是「让新手看到怎么用」）；`describeEvent` 的 id / 时间戳 / 截断渲染整体不要。
被淘汰：保留它只做 `newSessions()`——省 3 行却要新手跳文件。

**第 7 课合并原会话基础 + 自定义事件，删掉「状态 = 最新一条」与「带版本号 appendEvents」两幕**（本人裁定）：
前者在「按类型读事件」时一句话带过即可，后者不是基本使用。被淘汰：三门概念课各缩成 30 行——仍是三课、
仍是先概念后使用。

## 5. 课程设计

菜单总表（新）：

| 课 | 标题（`title()`） | 新手遇到的问题 | 比第 3 课多出的代码 | 调模型 |
|---|---|---|---|---|
| 3 | 会话记忆：三步接入 | 让 `ChatClient` 记住上下文 | 建会话服务 → `SessionAdvisors.builder(sessions).build()` → 每次请求 `.advisors(advisors).advisors(SessionAdvisors.session(id))` | 是 |
| 4 | 会话记忆：只带最近 N 条 | 聊久了 token 越来越多 | `.memory(m -> m.eventFilter(EventFilter.active().toBuilder().lastN(4).build()))` | 是 |
| 5 | 会话压缩：自动缩小上下文 | 上下文快撑爆了 | `.compaction(new TurnCountTrigger(3), WindowCompactionStrategy.builder().lastTurns(2).build())` | 是 |
| 6 | 会话召回：找回被压缩的内容 | 压缩掉的还想找回来 | `.sessionIdInToolContext(true)` + `.tools(SessionRecallTools.builder(sessions).build())` | 是 |
| 7 | 进阶：直接用 SessionService（不调模型） | 想知道会话里到底存了什么 | `create` → `appendMessage` / `appendEvent` → `getEvents(id, all / eventTypes)` | 否 |
| 8–12 | 多步 Agent / Advisor 顺序 / 工具搜索 / Skill / TodoWrite | — | 原 9–13 顺延，只改编号 | — |

每课代码骨架（实现以计划为准，但行数与结构不得超出这里划的范围）：

### 第 3 课 `SessionMemoryDemo`（约 55 行，含 javadoc）

```java
/** 示例 3：会话记忆——三步让 ChatClient 记住上下文。① 建会话服务 ② 挂 advisor ③ 每次请求带会话 id。 */
public class SessionMemoryDemo implements Demo {
    private final ChatClient chatClient;
    public SessionMemoryDemo(ChatClient chatClient) { this.chatClient = chatClient; }
    @Override public String title() { return "会话记忆：三步接入"; }
    @Override public int order() { return 3; }

    /** 包级可见：测试要检查跑完后会话里存了什么。 */
    SessionService sessions;

    @Override
    public void run() {
        // ① 会话服务：会话存在这里。内存仓库，进程退出即丢（落库见 springai-boot-demo 示例 4）
        sessions = DefaultSessionService.builder()
                .sessionRepository(InMemorySessionRepository.builder().build())
                .build();
        // ② advisor：发请求前把历史拼进 prompt，收到回答后把问答存进会话
        List<Advisor> advisors = SessionAdvisors.builder(sessions).build();
        // ③ 会话 id：同一个 id 就是同一段记忆；不同用户用不同 id
        String sessionId = "user-1";

        String q1 = "我最喜欢的编程语言是 Java，请记住。";
        System.out.println("问：" + q1 + "\n答：" + ask(advisors, sessionId, q1) + "\n");
        String q2 = "我刚才说我最喜欢的编程语言是什么？";
        System.out.println("问：" + q2 + "\n答：" + ask(advisors, sessionId, q2) + "\n");

        // 会话里存了什么：一问一答各是一条事件（事件 = 一条消息 + id + 时间戳）
        sessions.getEvents(sessionId, EventFilter.all())
                .forEach(e -> System.out.println("  " + e.getMessageType() + "  " + e.getMessage().getText()));
    }

    /** 每个请求都要带这两样：advisor 和会话 id。 */
    private String ask(List<Advisor> advisors, String sessionId, String question) {
        return chatClient.prompt().user(question)
                .advisors(advisors)
                .advisors(SessionAdvisors.session(sessionId))
                .call().content();
    }
}
```

### 第 4 课 `SessionWindowDemo`（新建，约 60 行）

```java
/** 示例 4：只带最近 N 条——聊久了 token 越来越多，就让模型只看最近的部分；历史一条不丢，全在会话里。 */
public class SessionWindowDemo implements Demo {
    // 字段 / 构造 / title()="会话记忆：只带最近 N 条" / order()=4 / sessions 字段：同第 3 课

    @Override
    public void run() {
        sessions = DefaultSessionService.builder()
                .sessionRepository(InMemorySessionRepository.builder().build())
                .build();
        // 只多这两行：每次请求只带最近 4 条历史（演示用小数字，实际按 token 预算调大）
        EventFilter last4 = EventFilter.active().toBuilder().lastN(4).build();
        List<Advisor> advisors = SessionAdvisors.builder(sessions).memory(m -> m.eventFilter(last4)).build();
        String sessionId = "user-1";

        for (int i = 1; i <= 5; i++) {
            // 提问前读一次窗口：advisor 马上要带给模型的就是这几条
            System.out.println("第 " + i + " 轮  模型拿到历史 " + sessions.getEvents(sessionId, last4).size() + " 条");
            System.out.println("        答：" + ask(advisors, sessionId, "请记住：这是第 " + i + " 件事。"));
        }

        System.out.println("\n会话里的全部事件（" + sessions.getEvents(sessionId, EventFilter.all()).size() + " 条，一条没丢）：");
        sessions.getEvents(sessionId, EventFilter.all())
                .forEach(e -> System.out.println("  " + e.getMessageType() + "  " + e.getMessage().getText()));
    }

    private String ask(List<Advisor> advisors, String sessionId, String question) { /* 同第 3 课 */ }
}
```

### 第 5 课 `SessionCompactionDemo`（重写，约 65 行）

```java
/** 示例 5：会话压缩——上下文快撑爆时，自动把旧的回合移出模型视野；旧内容仍在会话里（示例 6 能找回来）。 */
public class SessionCompactionDemo implements Demo {
    // 字段 / 构造 / title()="会话压缩：自动缩小上下文" / order()=5 / sessions 字段：同第 3 课

    private static final String[] FACTS = { "我住在杭州。", "我养了一只猫，叫团子。", "我周末喜欢爬山。",
            "我最近在学 Rust。", "我最喜欢的编程语言是 Java。" };

    @Override
    public void run() {
        sessions = DefaultSessionService.builder()
                .sessionRepository(InMemorySessionRepository.builder().build())
                .build();
        List<Advisor> advisors = SessionAdvisors.builder(sessions)
                // 只多这两行：模型可见的回合超过 3 个就压缩，压缩后只留最近 2 个回合（演示用小数字）
                .compaction(new TurnCountTrigger(3), WindowCompactionStrategy.builder().lastTurns(2).build())
                .build();
        String sessionId = "user-1";

        // 每轮结束看一眼：会话里存了几条、模型能看到几条（EventFilter.active() 就是下次请求会带的历史）
        for (int i = 0; i < FACTS.length; i++) {
            ask(advisors, sessionId, "请记住：" + FACTS[i]);
            System.out.println("第 " + (i + 1) + " 轮后：会话里 " + sessions.getEvents(sessionId, EventFilter.all()).size()
                    + " 条，模型可见 " + sessions.getEvents(sessionId, EventFilter.active()).size() + " 条");
        }

        System.out.println("\n压缩后模型能看到的历史：");
        sessions.getEvents(sessionId, EventFilter.active())
                .forEach(e -> System.out.println("  " + e.getMessageType() + "  " + e.getMessage().getText()));
    }

    private String ask(List<Advisor> advisors, String sessionId, String question) { /* 同第 3 课 */ }
}
```

### 第 6 课 `SessionRecallDemo`（重写，约 65 行；不写 `RoundLoggingAdvisor`）

```java
/** 示例 6：会话召回——被压缩掉的内容还在会话里，把搜索工具注册给模型，它就能自己搜回来。 */
public class SessionRecallDemo implements Demo {
    // 字段 / 构造 / title()="会话召回：找回被压缩的内容" / order()=6 / sessions 字段：同第 3 课

    @Override
    public void run() {
        sessions = DefaultSessionService.builder()
                .sessionRepository(InMemorySessionRepository.builder().build())
                .build();
        List<Advisor> advisors = SessionAdvisors.builder(sessions)
                .compaction(new TurnCountTrigger(3), WindowCompactionStrategy.builder().lastTurns(2).build())  // 同第 5 课
                // 只多这一行：把会话 id 放进工具上下文，搜索工具才知道该搜哪个会话
                .sessionIdInToolContext(true)
                .build();
        String sessionId = "user-1";

        // 第 1 轮记住暗号，再聊 3 轮闲话；第 4 轮后触发压缩，暗号离开模型可见范围
        ask(advisors, sessionId, "请记住：我的项目暗号是『海棠』。");
        for (String chat : List.of("今天天气不错。", "我中午吃了一碗面。", "下午还有一个会要开。")) {
            ask(advisors, sessionId, chat);
        }
        System.out.println("第 4 轮后：会话里 " + sessions.getEvents(sessionId, EventFilter.all()).size()
                + " 条，模型可见 " + sessions.getEvents(sessionId, EventFilter.active()).size() + " 条——暗号已不在可见范围。\n");

        // 第 5 轮：只多一个 .tools(..)，把 Spring AI 自带的会话搜索工具注册给模型
        String question = "我最早告诉你的项目暗号是什么？（看不到的话用会话搜索工具查）";
        String answer = chatClient.prompt().user(question)
                .advisors(advisors)
                .advisors(SessionAdvisors.session(sessionId))
                .tools(SessionRecallTools.builder(sessions).build())
                .call().content();
        System.out.println("问：" + question + "\n答：" + answer + "\n");

        // 搜回来的是一段摘录，只进这一轮的 prompt；暗号那一轮并没有回到模型可见范围
        System.out.println("第 5 轮后：会话里 " + sessions.getEvents(sessionId, EventFilter.all()).size()
                + " 条，模型可见 " + sessions.getEvents(sessionId, EventFilter.active()).size()
                + " 条——暗号是搜索工具从会话里找回来的，旧内容并没有回到可见范围。");
    }

    private String ask(List<Advisor> advisors, String sessionId, String question) { /* 同第 3 课 */ }
}
```

### 第 7 课 `SessionBasicsDemo`（重写为进阶，约 65 行，不调模型、无参构造）

```java
/** 示例 7（进阶）：直接用 SessionService——前四课的存与读都是 advisor 代劳的，这一课自己动手做一遍。 */
public class SessionBasicsDemo implements Demo {
    /** 自己的事件类型：名字要大写，带自己的前缀免得和框架将来的类型撞名。 */
    static final EventType PROGRESS = EventType.of("DEMO.PROGRESS");
    @Override public String title() { return "进阶：直接用 SessionService（不调模型）"; }
    @Override public int order() { return 7; }

    SessionService sessions;

    @Override
    public void run() {
        sessions = DefaultSessionService.builder()
                .sessionRepository(InMemorySessionRepository.builder().build())
                .build();
        String sessionId = "order-1001";

        // ① 建会话（第 3 课里 advisor 替你做了这一步）
        sessions.create(CreateSessionRequest.builder().id(sessionId).build());
        // ② 追加事件：一条消息就是一个事件；也可以追加自己类型的事件，数据放 payload
        sessions.appendMessage(sessionId, UserMessage.builder().text("帮我查一下明天的天气。").build());
        sessions.appendEvent(SessionEvent.builder().sessionId(sessionId).type(PROGRESS)
                .payload("step", "research").payload("percent", 20).build());
        sessions.appendMessage(sessionId, AssistantMessage.builder().content("明天晴，26℃。").build());
        sessions.appendEvent(SessionEvent.builder().sessionId(sessionId).type(PROGRESS)
                .payload("step", "done").payload("percent", 100).build());

        // ③ 读回来：整份日志 / 只要某一种事件（进度这种运行状态不进 prompt，要用 eventTypes 从整份日志里读）
        System.out.println("会话 " + sessionId + " 的全部事件：");
        for (SessionEvent e : sessions.getEvents(sessionId, EventFilter.all())) {
            System.out.println("  " + (e.hasMessage() ? e.getMessageType() + "  " + e.getMessage().getText()
                    : e.getType() + "  " + e.getPayload()));
        }
        System.out.println("\n只看进度事件：");
        sessions.getEvents(sessionId, EventFilter.builder().eventTypes(Set.of(PROGRESS)).build())
                .forEach(e -> System.out.println("  " + e.getPayload()));
        // 想知道「现在进行到哪了」就取最后一条：日志只追加，要改状态就再追加一条
    }
}
```

## 6. 测试改造（先红后绿；全部不需要 API key）

| 测试类 | 处理 | 钉住的断言（跑 `demo.run()` 后） |
|---|---|---|
| `SessionMemoryDemoTest` | 重写 | 日志 4 条 `USER, ASSISTANT, USER, ASSISTANT`；`promptSizes == [1, 3]`；带 `defaultSystem` 时每次 prompt 以 `SYSTEM` 开头、日志仍无 SYSTEM。删掉 `describeEvent` 两个用例 |
| `SessionWindowDemoTest` | 新建（从 `SessionMemoryExtrasTest.lastNWindow…` 迁来） | `promptSizes == [1, 3, 5, 5, 5]`；日志 10 条、无 `COMPACTION` |
| `SessionCompactionDemoTest` | 重写 | `promptSizes == [1, 3, 5, 7, 5]`；日志 11、可见 6；第 9 条类型 `COMPACTION` 且 `hasMessage()` 为假；前 6 条事件压缩前后 id 与文本不变。删掉 `TurnStat` / `renderLog` / 工具回合三个用例 |
| `SessionRecallDemoTest` | 重写 | 回答含「海棠」；`promptSizes == [1, 3, 5, 7, 5, 7]`；日志 13、可见 8；第 11 条（4 轮 8 条 + 边界 1 条 + 本轮提问 1 条之后）`hasToolCalls()` 为真且工具名 `conversation_search`；暗号那一轮的 id 不在可见集合里。保留 `recallArguments`（`arg0` 坑）与 `recallArgumentsTargetTheKeywordParameter` |
| `SessionBasicsDemoTest` | 重写 | 日志 4 条，类型序列 `user, DEMO.PROGRESS, assistant, DEMO.PROGRESS`；`eventTypes(PROGRESS)` 两条，payload 分别为 `{step=research, percent=20}` / `{step=done, percent=100}`；可见（`active()`）只有 2 条消息 |
| `SessionMemoryExtrasTest` | 精简 | 只留 `summaryCompactionKeepsSyntheticSummaryTurnInView`（README 第 5 课「延伸：配摘要器」的依据）；`lastN` 用例迁走；`SessionDemoSupport.newSessions()` 改为测试里内联建服务 |
| `AgentDemoApplicationTest` | 修改 | 顺序断言改为 1–12 与新类名列表；`lessonsWithoutModelNeedNoChatClient` 只剩 `new SessionBasicsDemo().run()`；`chatMemoryDemosAreKeptButMarkedDeprecated` 的下标 9 → 8 |
| `SessionEventFilterDemoTest`、`SessionCustomEventDemoTest` | 删除 | — |

变异确认：每个断言至少做一次「改坏配置里的一个数字 → 变红 → 改回」。注意第 4 课把 `lastN(4)` 改成 `lastN(3)`
**不会**变红——两者在本场景下窗口相同，这是已知事实（§2.2）；要改成 `lastN(2)` 才会变红。

## 7. README 与编号同步

**`springai-agent-demo/README.md`**（课程部分整段重写，第 36–467 行 → 约 120 行）：

- 示例清单表：3–7 按新标题与「你将学到」重写；8–12 顺延。
- 课程总表：课 | 遇到的问题 | 多加的代码 | 调模型 | 对应官方页（一行链接，不讲内容）。
- 每课详解固定四段：**一句目标**（两行以内）→ **代码**（与示例 `run()` 的核心一致，省略 `title()` / `order()`）→
  **真实输出**（≤ 12 行，真机跑出来）→ **要点**（≤ 3 条，只写使用上要知道的事：id 怎么来、小数字是为了演示、
  内存仓库重启即丢）。
- 概念只在用到的地方各一句：第 3 课「事件 = 一条消息 + id + 时间戳」；第 5 课「可见 = `EventFilter.active()`，
  就是下次请求会带的历史；被压缩的内容仍在会话里」；第 7 课「自己类型的事件不进 prompt」。
- 第 5 课末尾保留「延伸：配摘要器」三行代码 + 两句话（依据 `SessionMemoryExtrasTest`）。
- 删除：「是什么 / 为什么存在 / 什么时候用」三段式、advisor 分工表、`merge` 规则、边界 payload、`arg0`、
  「系统提示词为什么被拒绝」整节、`-parameters` 说明、所有超过 12 行的输出。
- 示例 2 / 9（Advisor 顺序）里的交叉引用改为新编号；示例 10–12（原 11–13）正文只改编号。
- 运行说明第 9 行：「示例 7 不调模型，没有 key 也能跑」。
- **README 代码块的范围**（builder check 后本人裁定）：第 3 课与第 7 课贴完整 `run()`（含私有 `ask()`——第一课要把
  「每个请求带 advisor 和会话 id」看全）；第 4–6 课只贴「建服务 + advisors 配置 + 一次提问」的接线部分，不贴循环打印
  与 `ask()`。真实输出 ≤ 12 行：中间重复的事件行用「…」省略、条数行原样、回答文本截到一行并标「节选」。
  课程部分总长是软目标（≤ 180 行），四段结构优先于行数。

**根 `README.md`**：第②步表 3–12 重排（3–7 新标题、一行「你将学到」、8–12 顺延）；第 102–103 行改为
「示例 3–7 是一门以用为主线的小课：第 3 课三步接入，之后每遇到一个问题多加一两行配置」；第 32 行同步。

**`AGENTS.md`**：模块表第②步「会话课程六课（…）」→「会话课程五课（三步接入 / 只带最近 N 条 / 压缩 / 召回 /
进阶直接用 SessionService，即 Session Memory）」。

**各 Demo 的编号**：`ChatMemoryDemo` javadoc「第 3–7 课」→「示例 3 起」、「示例 5」→「示例 3」；
`MultiStepAgentDemo` 9→8、`ToolMemoryAdvisorDemo` 10→9（javadoc 里「见示例 6」→「示例 5」）、
`ToolSearchDemo` 11→10、`SkillToolDemo` 12→11、`TodoWriteToolDemo` 13→12（`order()` 与 javadoc 同改）。

## 8. 规模与留给实施者

规模：**一个项目**——改 4 个示例类、新建 1 个、删 3 个主类（`SessionEventFilterDemo`、`SessionCustomEventDemo`、
`SessionDemoSupport`）与 2 个测试类、重写 5 个测试类、README 课程部分整段重写、两处交叉文档同步。按
`writing-plans` 拆任务，每课一个任务（先改测试看红 → 重写示例 → 绿 → 提交）。

留给实施者裁定（不改变要构建的东西）：

- 示例里 `ask()` 的参数顺序、`sessionId` 常量名、`FACTS` 用数组还是 `List.of`。
- 变异确认的具体改法。

builder check 后本人补的两条裁定（不改变要构建的东西）：

- **事件列表在示例里原样打印** `e.getMessageType() + "  " + e.getMessage().getText()`，不折叠空白、不截断、不加渲染代码。
  代价：真机上模型的回答是多段时，一条事件在控制台占多行——接受，这正是模型的真实回答；README 侧截到一行并标「节选」
  （现 README 已是此惯例：60 字符截断 + 「…」）。
- README 代码块的范围与输出省略规则见 §7 末条。
