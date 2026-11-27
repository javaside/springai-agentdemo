# Session Memory 课程化重构 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 把 `springai-agent-demo` 的会话示例重排成一门从零开始的课程（第 3–8 课，与官方 Session Memory 文档页一一对应）：
新增会话基础 / 事件过滤 / 自定义事件三课（不调模型），现有会话记忆 / 压缩 / 召回三课改号为 5 / 6 / 7 并各补一个观察点，
原示例 6–10 顺延为 9–13，文档同步。

**Architecture:** 沿 2026-11-25 的口径——每个示例把「跑对话 / 读日志与视图」抽成 `static` 包内方法返回 `record`，`run()`
只打印；可测逻辑由不需要 key 的单测钉住。三课新示例无参构造、只用 `SessionService`；日志行的渲染
`describeEvent` 从 `SessionMemoryDemo` 下沉到 `SessionDemoSupport` 供各课共用。

**Tech Stack:** Java 17、Maven、Spring AI 2.1.0（`spring-ai-session` / `spring-ai-session-advisor`）、JUnit 5。

**Spec:** `docs/superpowers/specs/2026-11-28-session-course-design.md`（§5 各课设计、§7 用例表、§6 菜单总表）

## Global Constraints

- Java 17 语言级别；注释、输出、文档、提交信息全中文；提交前缀 `feat:` / `test:` / `refactor:` / `docs:`；一次提交只做一件事，
  功能与测试同提交。
- 分支 `feature/session-course`，不直接提交 main；完成后 `--no-ff` 合并，不推送。
- agent-demo **不新增依赖**（第 8 课只用到 `spring-ai-session` 已有的 `EventType` / `appendEvents`）；禁止引入 Spring Boot。
- 测试命令：`mvn -pl springai-agent-demo -am test`；单类
  `mvn -pl springai-agent-demo -am test -Dtest='XxxTest' -Dsurefire.failIfNoSpecifiedTests=false`。禁止整仓 `mvn test`。
- Session API 以本机 `~/.m2` 的 2.1.0 sources jar 为准（已 `unzip` 到 `/tmp/sai-src`）；`appendEvent` 前必须 `create` /
  `findOrCreate`（内存仓库对不存在的会话抛 `Session not found`）；对不带消息的事件先判 `hasMessage()`。
- 「示例只用已教 API」：第 3 / 4 课不得出现 `ChatClient` / `SessionAdvisors`；第 5 课才能出现 `SessionAdvisors`；
  第 6 课才能出现 `compact` / `TurnCountTrigger`；第 7 课才能出现 `SessionRecallTools`；第 8 课才能出现 `EventType.of` /
  `appendEvents(…, version)`。
- 文档内链接相对路径；官方外链用稳定版 `https://docs.spring.io/spring-ai/reference/api/session/...`（2026-11-28 curl 均 200）。
- 真机输出：三课新示例不需要 key；第 5–7 课的输出需要 `DEEPSEEK_API_KEY`（已在环境中，不打印、不落盘、不进文档）。
  README 的输出必须是真机跑出来的。
- 不动 `CHANGELOG.md`、release notes、版本号、`springai-code-tui`、`springai-boot-demo`。

## Review Focus

1. **第 3 / 4 课偷偷用了 ChatClient** → 读源码 grep `ChatClient|SessionAdvisors` 必须为空（Task 1 / 2）。
2. **手工构造的工具回合被 `hasToolCalls()` 判为 false**（`AssistantMessage.builder()` 漏 `toolCalls`，或 `ToolCall` 构造参数错位）
   → Task 1 的 `threeTurnsAppendEightEvents…` 断言 `log.get(3).hasToolCalls()`。
3. **`splitTurns` 把工具回合拆开** → 断言各回合大小 2 / 4 / 2，且第 2 回合首条 `isTurnStart()`、其余三条不是。
4. **窗口断言写成 `>=`**（设计要求具体值）→ Task 2 的 `lastN(4)` / `lastN(3)` 都必须等于日志第 3–8 条的 id。
5. **第 8 课的版本号断言**：两次 `tryClaim` 用同一个 `v`，第二次必须 `false`，且 `getEventVersion == v + 1`（不是 +2）。
6. **改号漏改**（README / 注释里的编号与菜单对不上）→ Task 7 的 `AgentDemoApplicationTest` + 全仓 grep 复核。

## File Structure

```
springai-agent-demo/
└── src/
    ├── main/java/io/github/javaside/springai/agent/
    │   ├── AgentDemoApplication.java                 # Task 7 注册三课
    │   └── demo/
    │       ├── SessionDemoSupport.java               # Task 1 下沉 describeEvent；追加 createSession 助手
    │       ├── SessionBasicsDemo.java                # Task 1 新（第 3 课）
    │       ├── SessionEventFilterDemo.java           # Task 2 新（第 4 课）
    │       ├── SessionCustomEventDemo.java           # Task 3 新（第 8 课）
    │       ├── SessionMemoryDemo.java                # Task 4 系统提示词观察；Task 7 改号
    │       ├── SessionCompactionDemo.java            # Task 5 边界点名 + ⊥；Task 7 改号
    │       ├── SessionRecallDemo.java                # Task 6 代码直调；Task 7 改号
    │       ├── ChatMemoryDemo.java                   # Task 7 注释改引用
    │       ├── MultiStepAgentDemo.java               # Task 7 order 6→9
    │       ├── ToolMemoryAdvisorDemo.java            # Task 7 order 7→10
    │       ├── ToolSearchDemo.java                   # Task 7 order 8→11
    │       ├── SkillToolDemo.java                    # Task 7 order 9→12
    │       └── TodoWriteToolDemo.java                # Task 7 order 10→13
    └── test/java/io/github/javaside/springai/agent/
        ├── AgentDemoApplicationTest.java             # Task 7
        └── demo/
            ├── SessionBasicsDemoTest.java            # Task 1
            ├── SessionEventFilterDemoTest.java       # Task 2
            ├── SessionCustomEventDemoTest.java       # Task 3
            ├── SessionMemoryDemoTest.java            # Task 4
            ├── SessionCompactionDemoTest.java        # Task 5
            └── SessionRecallDemoTest.java            # Task 6
springai-agent-demo/README.md、README.md、AGENTS.md    # Task 8
docs/superpowers/specs/2026-11-28-session-course-design.md   # Task 9 回填实施记录
dev/session-memory-evidence/SessionCourseEvidence.java       # Task 0 取证程序（不属于任何构建）
```

---

### Task 0: 取证（不凭记忆写 API）

**Files:** Create `dev/session-memory-evidence/SessionCourseEvidence.java`

- [ ] 用 2.1.0 的 builder 手工构造 `AssistantMessage` 带 `toolCalls` 与 `ToolResponseMessage`，`appendMessage` 后断言
      `hasToolCalls()`、`getMessageType()`；实测 `findByMetadata(PRINCIPAL_NAME, …)` 对两个会话的返回；
      实测 `appendEvents` 同版本两次的结果与 `getEventVersion`；实测 `CompactionBoundary.from(边界事件)` 的
      `preservedEventIds` / `coveredEventCount`。
- [ ] 复跑命令写在类注释里（同 `SessionMemoryEvidence`）。输出贴进设计稿附录 B。

### Task 1: 第 3 课 `SessionBasicsDemo`（先红后绿）

**Files:** Create `SessionBasicsDemo.java`、`SessionBasicsDemoTest.java`；Modify `SessionDemoSupport.java`

**Interfaces:**
- `SessionDemoSupport`：新增 `static String describeEvent(int index, SessionEvent event, ZoneId zone)`（从 `SessionMemoryDemo`
  原样搬来，含 `body` / `clean` / `truncate`）；`static DateTimeFormatter`/常量随之搬。
- `SessionBasicsDemo`：`title()` = `会话基础：会话、事件、回合、视图`，`order()` = 3，无参构造；
  `record BasicsRun(Session session, Session bob, List<SessionEvent> log, List<SessionEvent> view, List<Message> activeMessages,
  List<List<SessionEvent>> turns, List<Session> aliceSessions, List<Session> bobSessions, String systemMessageRejection)`；
  `static BasicsRun play(SessionService sessions)`；`static List<List<SessionEvent>> splitTurns(List<SessionEvent> log)`；
  `static List<String> renderLog(List<SessionEvent> log, ZoneId zone)`；`static String describeSession(Session s, ZoneId zone)`。

- [ ] Step 1: 写 `SessionBasicsDemoTest` 的五个用例（设计稿 §7），`SessionMemoryDemoTest` 三例改为调 `SessionDemoSupport.describeEvent`。
- [ ] Step 2: 跑单测，确认红 = 编译失败（类不存在）。
- [ ] Step 3: 下沉 `describeEvent`，实现 `SessionBasicsDemo`。
- [ ] Step 4: 跑 `SessionBasicsDemoTest` + `SessionMemoryDemoTest` 全绿。
- [ ] Step 5: 变异：`splitTurns` 改成按 `hasToolCalls` 切 → 2 / 1 / 3 / 2 变红；`describeSession` 去掉 expiresAt 断言对象 → 用例红；改回。
- [ ] Step 6: 提交 `feat: 第 3 课会话基础——会话、事件、回合、视图（不调模型）`。

### Task 2: 第 4 课 `SessionEventFilterDemo`

**Interfaces:** `order()` = 4；`record FilterRun(List<SessionEvent> log, List<SessionEvent> all, List<SessionEvent> active,
List<SessionEvent> last4, last3, last2, last1, users, messages)`；`static FilterRun read(SessionService, String sessionId)`；
`static String describeWindow(List<SessionEvent> log, List<SessionEvent> window)`。

- [ ] Step 1: 三个用例先写；红 = 编译失败。
- [ ] Step 2: 实现；`read` 内部调用 `SessionBasicsDemo.play(sessions)` 取同一段对话（会话 id 由 `play` 决定）。
- [ ] Step 3: 变异：`describeWindow` 用 `window` 自身下标而不是在日志里定位 → `#1 #2 …` 变红；`read` 里 `lastN(3)` 写成 `lastN(4)` → 与设计表相同的巧合不红——
      改用 `lastN(2)` vs `lastN(1)` 的差异（2 条 vs 若未扩回合会得 1 条）钉住：把 `lastN(1)` 改成 `lastN(2)` 时用例仍绿，
      所以再加一条断言 `last1.size() == 2 && last1.get(0).isTurnStart()`；改回。
- [ ] Step 4: 提交 `feat: 第 4 课事件过滤——读日志、读视图、开窗口（不调模型）`。

### Task 3: 第 8 课 `SessionCustomEventDemo`

**Interfaces:** `order()` = 8；`static final EventType PROGRESS = EventType.of("DEMO.PROGRESS")`、`CLAIM = EventType.of("DEMO.CLAIM")`；
`record CustomEventRun(String sessionId, List<SessionEvent> log, List<SessionEvent> view, List<SessionEvent> progress,
SessionEvent newestProgress, long versionBefore, boolean firstClaim, boolean secondClaim, List<SessionEvent> claims)`；
`static CustomEventRun play(SessionService sessions)`；`static boolean tryClaim(SessionService, String sessionId, String owner,
long expectedVersion)`；`static String describePayload(SessionEvent event)`。

- [ ] Step 1: 三个用例先写；红。
- [ ] Step 2: 实现。
- [ ] Step 3: 变异：`tryClaim` 改用 `appendEvent`（不带版本）→ 第二次也 `true` 变红；`describePayload` 不排序 → 精确字符串红；改回。
- [ ] Step 4: 提交 `feat: 第 8 课自定义事件——运行状态记进日志、带版本号追加（不调模型）`。

### Task 4: 第 5 课 `SessionMemoryDemo` 补观察点

- [ ] Step 1: 新用例 `systemPromptIsNeverStoredInTheLog`：用 `AgentDemoApplication.buildChatClient(model)`（带 `defaultSystem`）
      跑 `runTwoTurns`，断言日志 4 条无 SYSTEM、`promptSizes` = [1, 3]（系统消息由 advisor 每次从代码拼，不入日志）。先红（断言
      暂时对着一个不存在的字段？——不需要，直接写；它刻画库行为，首跑即绿时用变异确认：把 `buildChatClient` 换成无 system 的
      builder 不影响日志——改为断言 `model` 收到的 prompt 首条是 SYSTEM（需 `ScriptedChatModel` 记录首条类型））。
- [ ] Step 2: `run()` 末尾加一行输出；类注释重写为「第 3 课手写的 append / read，这里由两个 advisor 代劳」。
- [ ] Step 3: 提交 `feat: 第 5 课会话记忆补观察点——系统提示词不进会话`（改号在 Task 7）。

### Task 5: 第 6 课 `SessionCompactionDemo` 边界点名 + ⊥

- [ ] Step 1: `renderLogMarksWhichEventsAreStillInTheView` 期望前缀改 `⊥ #7`，新增 `contains("点名保留 #5 #6 #7 #8")`、
      `contains("覆盖 4 条")`；先红。
- [ ] Step 2: `renderLog`：边界行用 `⊥`，从 `CompactionBoundary.from(event)` 取 `preservedEventIds` 映射回序号、`coveredEventCount`。
- [ ] Step 3: 绿；变异：`coveredEventCount` 改成 `log.size() - preserved.size() + 1` → 红；改回。提交。

### Task 6: 第 7 课 `SessionRecallDemo` 代码直调搜索

- [ ] Step 1: `RecallRun` 加 `List<SessionEvent> codeHits`；用例断言两条、首条 USER 含「海棠」。先红（record 无此字段）。
- [ ] Step 2: `seedAndRecall` 在第 5 轮前 `searchEvents(SID, EventQuery.keyword(SECRET_KEYWORD))`；`run()` 打印。
- [ ] Step 3: 绿；提交。

### Task 7: 菜单重排（机械改动，一个提交）

- [ ] Step 1: `SessionMemoryDemo` order 3→5 + 标题 + 注释；`SessionCompactionDemo` 4→6；`SessionRecallDemo` 5→7；
      `MultiStepAgentDemo` 6→9；`ToolMemoryAdvisorDemo` 7→10；`ToolSearchDemo` 8→11；`SkillToolDemo` 9→12；`TodoWriteToolDemo` 10→13；
      类注释首行「示例 N」与交叉引用（§6 末段）同步；`ChatMemoryDemo`「见示例 3」→「第 3–7 课」。
- [ ] Step 2: `AgentDemoApplication.demos(..)` 注册三课（无参构造）；`AgentDemoApplicationTest` 改期望 `1..13`、类名列表、
      弃用下标 1 与 9，新增 `lessonsWithoutModelNeedNoChatClient`。
- [ ] Step 3: 全模块测试绿；`grep -rn '示例 ?[0-9]' springai-agent-demo/src` 逐条核对。提交 `refactor: 会话课程进菜单——3–8 课排序，原 6–10 顺延为 9–13`。

### Task 8: 文档同步

- [ ] Step 1: 真机跑示例 3–8（`java -jar springai-agent-demo/target/springai-agent-demo.jar`，菜单逐个跑），采集输出。
- [ ] Step 2: agent-demo README：13 行清单；课程总表；第 3 / 4 / 8 课详解新增；第 5 / 6 / 7 课详解改号补输出；原 7–10 → 10–13；
      延伸调整；外链改稳定版。
- [ ] Step 3: 根 README 第②步表；`AGENTS.md` 模块表一行。
- [ ] Step 4: 复核：README 里的命令逐条可复制运行；`grep -n '示例 ?[0-9]'` 对照菜单。提交 `docs: 会话课程 README 同步（含真机输出）`。

### Task 9: 回填与收尾

- [ ] 设计稿追加「实施记录」：真机输出节选、与设计的出入、TDD / 变异证据。提交 `docs: 设计稿实施记录`。
- [ ] 全量 `mvn -pl springai-agent-demo -am test`；`git status` 干净；`--no-ff` 合并到 main；更新项目记忆。
