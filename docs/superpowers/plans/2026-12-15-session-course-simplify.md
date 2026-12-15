# 会话课程瘦身 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 把 `springai-agent-demo` 的会话课程从「先概念后使用、每课塞满内部机制」改成「第 3 课三步接入，之后一课一个问题
一行配置」，示例代码只留用法本身，README 每课只留「一句目标 + 代码 + 输出 + 要点」。

**Architecture:** 五课各自独立、不共用辅助类：每课 `run()` 自己建 `SessionService`（内存仓库）、自己写私有 `ask()`，
把服务存进包级可见的 `sessions` 字段供测试断言；测试用 `ScriptedChatModel` 构造 `ChatClient`，跑 `demo.run()` 后断言
日志条数 / 类型序列与 `promptSizes()`。菜单重排与旧课删除放在五课都重写之后，一次改齐 `order()`、`demos()`、
`AgentDemoApplicationTest` 与各 javadoc 编号。

**Tech Stack:** Java 17、Spring AI 2.1（`spring-ai-session` / `spring-ai-session-advisor`）、JUnit 5、Maven。

**Spec:** `docs/superpowers/specs/2026-12-15-session-course-simplify-design.md`

## Global Constraints

- 语言级别 17（`maven.compiler.release=17`），不用更高版本语法。
- 测试命令一律带模块作用域与 `-am`：`mvn -pl springai-agent-demo -am test -Dtest='<类名>' -Dsurefire.failIfNoSpecifiedTests=false`；
  禁止整仓 `mvn test`。
- 示例代码约束：不写 helper 类、不返回过程数据 record、渲染函数 ≤ 10 行且只在非写不可处；每课 `run()` ≤ 70 行。
- 术语禁令（代码注释、打印、README 都不许出现）：harness、merge、synthetic、pinnedEventIds、「视图由边界按 id 点名」。
- API 出现顺序：第 4 课才出现 `eventFilter`，第 5 课才出现 `compaction`，第 6 课才出现 `SessionRecallTools`，
  第 7 课才出现 `appendEvent` / `EventType.of`。
- 真机输出必须真跑；`DEEPSEEK_API_KEY` 从 `~/.secrets` 引环境变量，不落盘、不打印、不写进任何文件。
- 分支 `feature/session-course-simplify`，不直接提交 `main`；完成后 `--no-ff` 合并。
- 提交信息 `type: 说明`（`feat:` / `refactor:` / `docs:` / `test:`），正文中文；一课一提交，功能与测试同一提交。
- 不改 `springai-boot-demo`、`springai-code-tui`、`CHANGELOG.md`、`docs/release-notes/*`、旧 spec / plan。
- 不开 `-parameters`；测试拼工具入参按 schema 属性名（沿用 `SessionRecallDemoTest.recallArguments`）。

## Review Focus

1. **没有 API key 启动**：菜单要能打开，第 7 课能跑完——`AgentDemoApplicationTest.lessonWithoutModelNeedsNoChatClient`（Task 5）。
2. **同一示例在菜单里连续运行两次**：每次 `run()` 新建会话服务，不能因 id 已存在抛 `SessionAlreadyExistsException`
   ——Task 6 测试 `runningTwiceDoesNotCollideOnTheSessionId`。
3. **压缩后的可见部分混进 COMPACTION 边界本身**：第 5 课可见事件必须全部 `hasMessage()`——Task 3 测试断言。
4. **第 6 课的 `.sessionIdInToolContext(true)` 被「精简」掉**：模型调用搜索工具会失败——Task 4 负向测试（先探针后断言）。
5. **共享 `ChatClient` 不带会话 id 也要能对话**：会话 advisors 只按请求传入——`AgentDemoApplicationTest.sharedChatClientNeedsNoSessionId`（Task 5 保留）。

## 文件结构

主代码 `springai-agent-demo/src/main/java/io/github/javaside/springai/agent/demo/`：

| 文件 | 处理 | 责任 |
|---|---|---|
| `SessionMemoryDemo.java` | 重写（Task 1） | 第 3 课：三步接入 |
| `SessionWindowDemo.java` | 新建（Task 2） | 第 4 课：只带最近 N 条 |
| `SessionCompactionDemo.java` | 重写（Task 3） | 第 5 课：压缩 |
| `SessionRecallDemo.java` | 重写（Task 4） | 第 6 课：召回 |
| `SessionBasicsDemo.java` | 重写（Task 6） | 第 7 课：进阶，直接用 `SessionService` |
| `SessionEventFilterDemo.java`、`SessionCustomEventDemo.java` | 删除（Task 5） | 内容并入第 7 课 |
| `SessionDemoSupport.java` | 删除（Task 6） | 辅助类整体不要 |
| `AgentDemoApplication.java` | 修改（Task 5） | `demos()` 列表与 javadoc |
| `ChatMemoryDemo` / `MultiStepAgentDemo` / `ToolMemoryAdvisorDemo` / `ToolSearchDemo` / `SkillToolDemo` / `TodoWriteToolDemo` | 修改（Task 5） | 只改 `order()` 与 javadoc 里的编号 |

测试 `springai-agent-demo/src/test/java/io/github/javaside/springai/agent/demo/`（`AgentDemoApplicationTest` 在上一级 `agent` 包）：

| 文件 | 处理 |
|---|---|
| `SessionMemoryDemoTest` / `SessionCompactionDemoTest` / `SessionRecallDemoTest` / `SessionBasicsDemoTest` | 重写 |
| `SessionWindowDemoTest` | 新建 |
| `SessionMemoryExtrasTest` | 精简（Task 6） |
| `SessionEventFilterDemoTest`、`SessionCustomEventDemoTest` | 删除（Task 5） |
| `AgentDemoApplicationTest` | 修改（Task 5） |
| `ScriptedChatModel` | 不动 |

文档：`springai-agent-demo/README.md`（Task 7）、根 `README.md` 与 `AGENTS.md`（Task 8）。

**五课共用的约定**（各任务 Interfaces 不再重复）：每课都有

```java
static final String SESSION_ID = "user-1";   // 第 7 课为 "order-1001"
SessionService sessions;                      // 包级可见，run() 里创建，供测试断言
private String ask(List<Advisor> advisors, String sessionId, String question)  // 同第 3 课
```

`order()` 在 Task 1–4、6 里**保持旧值不动**（3 / 5 / 6 / 7 课分别为 3、5、6、7；新建的第 4 课直接写 4），
Task 5 统一改成新值——否则 `AgentDemoApplicationTest` 的顺序断言会在中间提交里变红。

---

### Task 0: 开分支

- [ ] **Step 1: 确认工作树干净并开分支**

Run: `git status --short && git checkout -b feature/session-course-simplify`
Expected: 无未提交改动；`Switched to a new branch 'feature/session-course-simplify'`

---

### Task 1: 第 3 课 `SessionMemoryDemo`——三步接入

**Files:**
- Modify: `springai-agent-demo/src/main/java/io/github/javaside/springai/agent/demo/SessionMemoryDemo.java`（整文件重写）
- Test: `springai-agent-demo/src/test/java/io/github/javaside/springai/agent/demo/SessionMemoryDemoTest.java`（整文件重写）

**Interfaces:**
- Consumes: `ScriptedChatModel`（构造 `Function<Prompt, ChatResponse>`；`promptSizes()` / `promptTypeSequences()` /
  静态 `text()` / `lastUserText()`）。
- Produces: `SessionMemoryDemo(ChatClient)`；`String title()` = `"会话记忆：三步接入"`；`int order()` = `5`（旧值，Task 5 改 3）；
  `static final String SESSION_ID = "user-1"`；`SessionService sessions`；`void run()`；私有 `ask(List<Advisor>, String, String)`。

- [ ] **Step 1: 重写 `SessionMemoryDemoTest`**

```java
class SessionMemoryDemoTest {

    static ScriptedChatModel echo() {
        return new ScriptedChatModel(p -> ScriptedChatModel.text("回声：" + ScriptedChatModel.lastUserText(p)));
    }

    @Test
    void twoTurnsStoreFourEventsAndSecondPromptCarriesTheHistory() {
        ScriptedChatModel model = echo();
        SessionMemoryDemo demo = new SessionMemoryDemo(ChatClient.builder(model).build());

        demo.run();

        assertEquals(List.of(MessageType.USER, MessageType.ASSISTANT, MessageType.USER, MessageType.ASSISTANT),
                demo.sessions.getEvents(SessionMemoryDemo.SESSION_ID, EventFilter.all())
                        .stream().map(SessionEvent::getMessageType).toList());
        assertEquals(List.of(1, 3), model.promptSizes());
    }

    @Test
    void systemPromptIsSentOnEveryRequestButNeverStored() {
        ScriptedChatModel model = echo();
        SessionMemoryDemo demo = new SessionMemoryDemo(
                ChatClient.builder(model).defaultSystem("你是一个中文 AI 助手。").build());

        demo.run();

        assertEquals(List.of(List.of("SYSTEM", "USER"), List.of("SYSTEM", "USER", "ASSISTANT", "USER")),
                model.promptTypeSequences());
        assertTrue(demo.sessions.getEvents(SessionMemoryDemo.SESSION_ID, EventFilter.all())
                .stream().noneMatch(e -> e.getMessageType() == MessageType.SYSTEM));
    }
}
```

- [ ] **Step 2: 跑测试确认红**

Run: `mvn -pl springai-agent-demo -am test -Dtest='SessionMemoryDemoTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: COMPILATION ERROR——`SessionMemoryDemo` 没有 `SESSION_ID` / `sessions`。

- [ ] **Step 3: 整文件重写 `SessionMemoryDemo`**

按 spec §5 第 3 课骨架：javadoc 三行（示例 3、三步、一句话说明大模型无状态所以要带历史）；`run()` 里 ①②③ 三段注释、
两次 `ask`、末尾 `forEach` 打印事件（`e.getMessageType() + "  " + e.getMessage().getText()`，原样不截断）；
私有 `ask()` 五行。不引用 `SessionDemoSupport`。

- [ ] **Step 4: 跑测试确认绿**

Run: 同 Step 2。Expected: `Tests run: 2, Failures: 0`。

- [ ] **Step 5: 变异确认**

把 `ask()` 里的 `.advisors(SessionAdvisors.session(sessionId))` 注释掉再跑：Expected 第一个用例红
（日志为空或 `promptSizes` 为 `[1, 1]`）；改回，再跑一次确认绿。

- [ ] **Step 6: Commit**

```bash
git add springai-agent-demo/src/main/java/io/github/javaside/springai/agent/demo/SessionMemoryDemo.java \
        springai-agent-demo/src/test/java/io/github/javaside/springai/agent/demo/SessionMemoryDemoTest.java
git commit -m "refactor: 第 3 课会话记忆改为三步接入——代码只留用法，去掉辅助类与过程数据"
```

---

### Task 2: 第 4 课 `SessionWindowDemo`——只带最近 N 条

**Files:**
- Create: `springai-agent-demo/src/main/java/io/github/javaside/springai/agent/demo/SessionWindowDemo.java`
- Test: `springai-agent-demo/src/test/java/io/github/javaside/springai/agent/demo/SessionWindowDemoTest.java`（新建）

**Interfaces:**
- Consumes: Task 1 的 `ask()` 写法（每课自己写一遍）、`ScriptedChatModel`。
- Produces: `SessionWindowDemo(ChatClient)`；`title()` = `"会话记忆：只带最近 N 条"`；`order()` = `4`；`SESSION_ID = "user-1"`；
  `sessions`；`run()`。

- [ ] **Step 1: 写 `SessionWindowDemoTest`**

```java
class SessionWindowDemoTest {

    @Test
    void promptIsCappedAtTheWindowWhileTheLogKeepsEverything() {
        ScriptedChatModel model = new ScriptedChatModel(p -> ScriptedChatModel.text("回声：" + ScriptedChatModel.lastUserText(p)));
        SessionWindowDemo demo = new SessionWindowDemo(ChatClient.builder(model).build());

        demo.run();

        List<SessionEvent> log = demo.sessions.getEvents(SessionWindowDemo.SESSION_ID, EventFilter.all());
        assertEquals(10, log.size());                                                    // 5 轮一问一答，一条没丢
        assertTrue(log.stream().noneMatch(e -> e.getType().equals(EventType.COMPACTION))); // 只开窗口，没压缩
        assertEquals(List.of(1, 3, 5, 5, 5), model.promptSizes());                       // 第 3 轮起只带 4 条历史
    }
}
```

- [ ] **Step 2: 跑测试确认红**

Run: `mvn -pl springai-agent-demo -am test -Dtest='SessionWindowDemoTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: COMPILATION ERROR——`SessionWindowDemo` 不存在。

- [ ] **Step 3: 实现 `SessionWindowDemo`**

按 spec §5 第 4 课骨架：`EventFilter last4 = EventFilter.active().toBuilder().lastN(4).build();`
`SessionAdvisors.builder(sessions).memory(m -> m.eventFilter(last4)).build()`；`for` 5 轮，每轮提问前打印
`"第 i 轮  模型拿到历史 " + sessions.getEvents(sessionId, last4).size() + " 条"`，再 `ask` 并打印答；末尾打印全部事件。
javadoc 两行：聊久了 token 越来越多，只让模型看最近 N 条；历史一条不丢。**不加入 `AgentDemoApplication.demos()`**（Task 5）。

- [ ] **Step 4: 跑测试确认绿**

Run: 同 Step 2。Expected: `Tests run: 1, Failures: 0`。

- [ ] **Step 5: 变异确认**

把 `lastN(4)` 改成 `lastN(2)`：Expected 红（`promptSizes` 为 `[1, 3, 3, 3, 3]`）；改回确认绿。
（`lastN(4)` → `lastN(3)` 在本场景不变红，是已知事实，不用试。）

- [ ] **Step 6: Commit**

```bash
git add springai-agent-demo/src/main/java/io/github/javaside/springai/agent/demo/SessionWindowDemo.java \
        springai-agent-demo/src/test/java/io/github/javaside/springai/agent/demo/SessionWindowDemoTest.java
git commit -m "feat: 第 4 课只带最近 N 条——一行 eventFilter 配置"
```

---

### Task 3: 第 5 课 `SessionCompactionDemo`——自动压缩

**Files:**
- Modify: `springai-agent-demo/src/main/java/io/github/javaside/springai/agent/demo/SessionCompactionDemo.java`（整文件重写）
- Test: `springai-agent-demo/src/test/java/io/github/javaside/springai/agent/demo/SessionCompactionDemoTest.java`（整文件重写）

**Interfaces:**
- Produces: `title()` = `"会话压缩：自动缩小上下文"`；`order()` = `6`（旧值，Task 5 改 5）；`SESSION_ID = "user-1"`；`sessions`；`run()`。
  不再有 `TurnStat` / `ToolTurnRun` / `playPlainTurns` / `compactingAdvisors` / `renderLog`。

- [ ] **Step 1: 重写 `SessionCompactionDemoTest`**

```java
class SessionCompactionDemoTest {

    @Test
    void logKeepsGrowingWhileTheVisiblePartShrinksAfterCompaction() {
        ScriptedChatModel model = new ScriptedChatModel(p -> ScriptedChatModel.text("回声：" + ScriptedChatModel.lastUserText(p)));
        SessionCompactionDemo demo = new SessionCompactionDemo(ChatClient.builder(model).build());

        demo.run();

        List<SessionEvent> log = demo.sessions.getEvents(SessionCompactionDemo.SESSION_ID, EventFilter.all());
        List<SessionEvent> visible = demo.sessions.getEvents(SessionCompactionDemo.SESSION_ID, EventFilter.active());
        assertEquals(List.of(MessageType.USER, MessageType.ASSISTANT, MessageType.USER, MessageType.ASSISTANT,
                MessageType.USER, MessageType.ASSISTANT, MessageType.USER, MessageType.ASSISTANT),
                log.subList(0, 8).stream().map(SessionEvent::getMessageType).toList());   // 前 4 轮原样在日志里
        assertEquals(EventType.COMPACTION, log.get(8).getType());                           // 第 9 条：第 4 轮后的压缩边界
        assertFalse(log.get(8).hasMessage());
        assertEquals(11, log.size());                                                        // 10 条问答 + 1 条边界
        assertEquals(6, visible.size());                                                     // 最近 2 个回合 + 第 5 轮
        assertTrue(visible.stream().allMatch(SessionEvent::hasMessage));                     // 边界本身不进可见部分
        assertEquals(List.of(1, 3, 5, 7, 5), model.promptSizes());                           // 第 5 轮只带 4 条历史
    }
}
```

- [ ] **Step 2: 跑测试确认红**

Run: `mvn -pl springai-agent-demo -am test -Dtest='SessionCompactionDemoTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: COMPILATION ERROR——`SessionCompactionDemo` 没有 `SESSION_ID` / `sessions`。

- [ ] **Step 3: 整文件重写 `SessionCompactionDemo`**

按 spec §5 第 5 课骨架：`FACTS` 五句话；`compaction(new TurnCountTrigger(3), WindowCompactionStrategy.builder().lastTurns(2).build())`；
`for` 五轮，每轮后打印 `"第 i 轮后：会话里 N 条，模型可见 M 条"`；末尾打印 `EventFilter.active()` 的事件。
javadoc 两行：上下文快撑爆时自动把旧回合移出模型视野；旧内容仍在会话里（示例 6 能找回来）。

- [ ] **Step 4: 跑测试确认绿**

Run: 同 Step 2。Expected: `Tests run: 1, Failures: 0`。

- [ ] **Step 5: 变异确认**

把 `new TurnCountTrigger(3)` 改成 `new TurnCountTrigger(4)`：Expected 红（日志 10、无边界、`promptSizes` 为 `[1,3,5,7,9]`）；
改回确认绿。

- [ ] **Step 6: Commit**

```bash
git add springai-agent-demo/src/main/java/io/github/javaside/springai/agent/demo/SessionCompactionDemo.java \
        springai-agent-demo/src/test/java/io/github/javaside/springai/agent/demo/SessionCompactionDemoTest.java
git commit -m "refactor: 第 5 课会话压缩瘦身——只留 compaction 两行配置与条数观察"
```

---

### Task 4: 第 6 课 `SessionRecallDemo`——找回被压缩的内容

**Files:**
- Modify: `springai-agent-demo/src/main/java/io/github/javaside/springai/agent/demo/SessionRecallDemo.java`（整文件重写）
- Test: `springai-agent-demo/src/test/java/io/github/javaside/springai/agent/demo/SessionRecallDemoTest.java`（整文件重写，保留 `recallArguments` 与 `recallArgumentsTargetTheKeywordParameter`）

**Interfaces:**
- Consumes: `SessionRecallTools.builder(sessions).build()`、`SessionRecallTools.SESSION_ID_CONTEXT_KEY`、`ToolCallbacks.from(..)[0].getToolDefinition().inputSchema()`。
- Produces: `title()` = `"会话召回：找回被压缩的内容"`；`order()` = `7`（旧值，Task 5 改 6）；`SESSION_ID = "user-1"`；`sessions`；`run()`。
  不再有 `SeededRun` / `RecallRun` / `seed` / `recall` / `RoundLoggingAdvisor`。

- [ ] **Step 1: 重写 `SessionRecallDemoTest`（两个正向用例 + 负向用例的骨架）**

```java
class SessionRecallDemoTest {

    /** 任意一个会话服务即可：拼工具入参只需要工具的 schema。 */
    static SessionService anySessions() {
        return DefaultSessionService.builder().sessionRepository(InMemorySessionRepository.builder().build()).build();
    }

    /** 问「暗号是什么」就请求搜索工具；拿到工具结果后把它原样说出来。 */
    static ScriptedChatModel recallModel(SessionService any) {
        return new ScriptedChatModel(p -> ScriptedChatModel.isToolResult(p)
                ? ScriptedChatModel.text("你最早说的是：" + ScriptedChatModel.firstToolResult(p))
                : ScriptedChatModel.lastUserText(p).contains("暗号是什么")
                        ? ScriptedChatModel.toolCall("conversation_search", recallArguments(any, "海棠"))
                        : ScriptedChatModel.text("回声：" + ScriptedChatModel.lastUserText(p)));
    }

    @Test
    void modelSearchesTheWholeLogAndAnswersFromOutsideTheVisiblePart() {
        ScriptedChatModel model = recallModel(anySessions());
        SessionRecallDemo demo = new SessionRecallDemo(ChatClient.builder(model).build());

        demo.run();

        List<SessionEvent> log = demo.sessions.getEvents(SessionRecallDemo.SESSION_ID, EventFilter.all());
        Set<String> visible = ids(demo.sessions.getEvents(SessionRecallDemo.SESSION_ID, EventFilter.active()));
        assertEquals(13, log.size());                                                   // 4 轮 8 条 + 边界 + 第 5 轮 4 条
        assertEquals(8, visible.size());
        assertTrue(log.get(10).hasToolCalls());                                          // 第 11 条：模型请求调用搜索工具
        assertEquals("conversation_search",
                ((AssistantMessage) log.get(10).getMessage()).getToolCalls().get(0).name());
        assertFalse(visible.contains(log.get(0).getId()));                               // 暗号那一轮仍不可见
        assertEquals(List.of(1, 3, 5, 7, 5, 7), model.promptSizes());
    }

    @Test
    void withoutSessionIdInToolContextTheToolCallFails() {
        // 负向：不带 .sessionIdInToolContext(true)，模型调用搜索工具时拿不到会话 id（异常类型与消息片段由 Step 5 探针填入）
        SessionService sessions = anySessions();
        sessions.create(CreateSessionRequest.builder().id("neg").build());
        List<Advisor> advisors = SessionAdvisors.builder(sessions).build();          // 注意：没有 sessionIdInToolContext(true)
        ChatClient client = ChatClient.builder(recallModel(sessions)).build();

        Exception ex = assertThrows(<探针异常类>.class, () -> client.prompt().user("暗号是什么")
                .advisors(advisors).advisors(SessionAdvisors.session("neg"))
                .tools(SessionRecallTools.builder(sessions).build()).call().content());
        assertTrue(ex.getMessage().contains("<探针消息片段>"), ex.getMessage());
    }

    // recallArgumentsTargetTheKeywordParameter、recallTool、recallArguments、ids：从现有文件原样保留
}
```

- [ ] **Step 2: 跑测试确认红**

Run: `mvn -pl springai-agent-demo -am test -Dtest='SessionRecallDemoTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: COMPILATION ERROR——`SessionRecallDemo` 没有 `SESSION_ID` / `sessions`（`<探针…>` 占位符此时也会报错，先随便填
`RuntimeException` / `""` 让它能编译，Step 5 再改）。

- [ ] **Step 3: 整文件重写 `SessionRecallDemo`**

按 spec §5 第 6 课骨架：advisors = 压缩 (3, 2) + `.sessionIdInToolContext(true)`；`ask` 四轮（第 1 轮暗号、后 3 轮闲话）；
打印第 4 轮后条数；第 5 轮直接 `chatClient.prompt()...tools(SessionRecallTools.builder(sessions).build())`；打印问 / 答 /
第 5 轮后条数。提问文案 `"我最早告诉你的项目暗号是什么？（看不到的话用会话搜索工具查）"`。

- [ ] **Step 4: 跑测试——两个正向用例绿**

Run: 同 Step 2。Expected: `modelSearchesTheWholeLog…` 与 `recallArgumentsTargetTheKeywordParameter` 绿；
`withoutSessionIdInToolContextTheToolCallFails` 此时断言的是占位值，红属预期，Step 5 修正后三个用例全绿。

- [ ] **Step 5: 探针填实负向用例**

把负向用例里的 `assertThrows(...)` 临时改成 `try { … } catch (Exception e) { e.printStackTrace(); }` 跑一次，
记下异常类名与消息里稳定的一段（如 `ToolContext is required`），写回 `<探针异常类>` / `<探针消息片段>`；
再跑确认 3 个用例全绿。变异：给负向用例的 advisors 加上 `.sessionIdInToolContext(true)` → 必须变红（不再抛异常）；去掉，确认绿。

- [ ] **Step 6: Commit**

```bash
git add springai-agent-demo/src/main/java/io/github/javaside/springai/agent/demo/SessionRecallDemo.java \
        springai-agent-demo/src/test/java/io/github/javaside/springai/agent/demo/SessionRecallDemoTest.java
git commit -m "refactor: 第 6 课会话召回瘦身——去掉轮次日志 advisor，只留搜索工具接线"
```

---

### Task 5: 菜单重排为 12 项——删两门旧概念课，统一编号

**Files:**
- Delete: `SessionEventFilterDemo.java`、`SessionCustomEventDemo.java`、`SessionEventFilterDemoTest.java`、`SessionCustomEventDemoTest.java`
- Modify: `AgentDemoApplication.java`（`demos()` 列表与两处 javadoc）、`AgentDemoApplicationTest.java`
- Modify（只改 `order()` 与 javadoc 编号）: `SessionMemoryDemo` 5→3、`SessionCompactionDemo` 6→5、`SessionRecallDemo` 7→6、
  `SessionBasicsDemo` 3→7、`MultiStepAgentDemo` 9→8、`ToolMemoryAdvisorDemo` 10→9（javadoc「见示例 6」→「见示例 5」）、
  `ToolSearchDemo` 11→10、`SkillToolDemo` 12→11、`TodoWriteToolDemo` 13→12；`ChatMemoryDemo` javadoc「第 3–7 课从零讲起」→
  「示例 3 起讲」、「和示例 5 并排对照」→「和示例 3 并排对照」。
- 不删 `SessionDemoSupport`（旧 `SessionBasicsDemo` 还在用，Task 6 一起删）。

**Interfaces:**
- Produces: `AgentDemoApplication.demos(client)` 返回 12 项，顺序 = `ToolCallingDemo, ChatMemoryDemo, SessionMemoryDemo, SessionWindowDemo,
  SessionCompactionDemo, SessionRecallDemo, SessionBasicsDemo, MultiStepAgentDemo, ToolMemoryAdvisorDemo, ToolSearchDemo, SkillToolDemo, TodoWriteToolDemo`，
  `order()` 恰为 1–12。

- [ ] **Step 1: 改 `AgentDemoApplicationTest`**

```java
    @Test
    void demosAreNumberedOneToTwelveInMenuOrder() {
        List<Demo> demos = AgentDemoApplication.demos(anyClient());

        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), demos.stream().map(Demo::order).toList());
        assertEquals(List.of("ToolCallingDemo", "ChatMemoryDemo", "SessionMemoryDemo", "SessionWindowDemo",
                "SessionCompactionDemo", "SessionRecallDemo", "SessionBasicsDemo", "MultiStepAgentDemo",
                "ToolMemoryAdvisorDemo", "ToolSearchDemo", "SkillToolDemo", "TodoWriteToolDemo"),
                demos.stream().map(d -> d.getClass().getSimpleName()).toList());
    }

    @Test
    void chatMemoryDemosAreKeptButMarkedDeprecated() {
        List<Demo> demos = AgentDemoApplication.demos(anyClient());

        assertEquals("对话记忆（ChatMemory，2.1 起已弃用）", demos.get(1).title());
        assertEquals("Advisor 顺序（ChatMemory，2.1 起已弃用）", demos.get(8).title());
    }

    @Test
    void lessonWithoutModelNeedsNoChatClient() {
        // 第 7 课无参构造、不调模型：没有 API key 也能跑
        assertDoesNotThrow(() -> new SessionBasicsDemo().run());
    }
```

去掉对 `SessionEventFilterDemo` 的 import；`sharedChatClientNeedsNoSessionId` 原样保留。

- [ ] **Step 2: 跑测试确认红**

Run: `mvn -pl springai-agent-demo -am test -Dtest='AgentDemoApplicationTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: `demosAreNumberedOneToTwelveInMenuOrder` 与 `chatMemoryDemosAreKeptButMarkedDeprecated` 红（列表仍是 13 项）。

- [ ] **Step 3: 删四个文件、改 `demos()` 与全部编号**

`demos()` 改为 12 项（顺序见 Interfaces）；其 javadoc「示例 3 / 4 / 8 是不调模型的会话课」→「示例 7 不调模型」；
`buildChatClient` javadoc 末尾「见 {@code SessionDemoSupport}」→「见各会话示例的 {@code run()}」。
然后按 Files 列表逐个改 `order()` 与 javadoc 编号。

- [ ] **Step 4: 跑测试确认绿，并编译整个模块**

Run: 同 Step 2 → Expected `Tests run: 4, Failures: 0`；
Run: `mvn -pl springai-agent-demo -am test-compile -q` → Expected: 无输出（退出码 0）。

- [ ] **Step 5: Commit**

```bash
git add -A springai-agent-demo/src
git commit -m "refactor: 菜单重排为 12 项——删事件过滤与自定义事件两课，会话课顺位 3–7"
```

---

### Task 6: 第 7 课 `SessionBasicsDemo`（进阶）+ 删 `SessionDemoSupport` + 精简 Extras 测试

**Files:**
- Modify: `SessionBasicsDemo.java`（整文件重写）、`SessionBasicsDemoTest.java`（整文件重写）
- Modify: `SessionMemoryExtrasTest.java`（删 `lastNWindow…`，内联建服务与提问）
- Delete: `SessionDemoSupport.java`

**Interfaces:**
- Produces: 无参构造；`title()` = `"进阶：直接用 SessionService（不调模型）"`；`order()` = `7`；`static final EventType PROGRESS = EventType.of("DEMO.PROGRESS")`；
  `SESSION_ID = "order-1001"`；`sessions`；`run()` 追加 4 条事件（user / PROGRESS{step=research, percent=20} / assistant / PROGRESS{step=done, percent=100}）。

- [ ] **Step 1: 重写 `SessionBasicsDemoTest`**

```java
class SessionBasicsDemoTest {

    @Test
    void logHoldsMessagesAndCustomEventsWhileTheViewHoldsOnlyMessages() {
        SessionBasicsDemo demo = new SessionBasicsDemo();
        demo.run();

        List<SessionEvent> log = demo.sessions.getEvents(SessionBasicsDemo.SESSION_ID, EventFilter.all());
        assertEquals(List.of("MESSAGE", "DEMO.PROGRESS", "MESSAGE", "DEMO.PROGRESS"),
                log.stream().map(e -> e.getType().toString()).toList());
        List<SessionEvent> progress = demo.sessions.getEvents(SessionBasicsDemo.SESSION_ID,
                EventFilter.builder().eventTypes(Set.of(SessionBasicsDemo.PROGRESS)).build());
        assertEquals(2, progress.size());
        assertEquals("research", progress.get(0).getPayload().get("step"));
        assertEquals(20, progress.get(0).getPayload().get("percent"));
        assertEquals("done", progress.get(1).getPayload().get("step"));
        assertEquals(100, progress.get(1).getPayload().get("percent"));
        assertEquals(List.of(MessageType.USER, MessageType.ASSISTANT),                      // 自定义事件不进可见部分
                demo.sessions.getEvents(SessionBasicsDemo.SESSION_ID, EventFilter.active())
                        .stream().map(SessionEvent::getMessageType).toList());
    }

    @Test
    void runningTwiceDoesNotCollideOnTheSessionId() {
        SessionBasicsDemo demo = new SessionBasicsDemo();
        demo.run();
        assertDoesNotThrow(demo::run);        // 每次 run() 新建会话服务：菜单里重复运行不会撞 id
    }
}
```

- [ ] **Step 2: 跑测试确认红**

Run: `mvn -pl springai-agent-demo -am test -Dtest='SessionBasicsDemoTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: COMPILATION ERROR——`SessionBasicsDemo` 没有 `PROGRESS` / `sessions`。

- [ ] **Step 3: 整文件重写 `SessionBasicsDemo`**

按 spec §5 第 7 课骨架（不删会话、不查版本号、不 `findByMetadata`）。

- [ ] **Step 4: 跑测试确认绿**

Run: 同 Step 2。Expected: `Tests run: 2, Failures: 0`。

- [ ] **Step 5: 精简 `SessionMemoryExtrasTest`、删 `SessionDemoSupport`**

删掉 `lastNWindowBoundsThePromptWhileTheLogKeepsEverything`；`summaryCompactionKeepsSyntheticSummaryTurnInView` 里
`SessionDemoSupport.newSessions()` 换成内联 builder，`SessionDemoSupport.ask(client, advisors, SID, "第" + i + "句")` 换成
`client.prompt().user("第" + i + "句").advisors(advisors).advisors(SessionAdvisors.session(SID)).call().content()`；
类 javadoc 改为「README 第 5 课『延伸：配摘要器』的依据」。删除 `SessionDemoSupport.java`。
Run: `mvn -pl springai-agent-demo -am test -Dtest='SessionMemoryExtrasTest' -Dsurefire.failIfNoSpecifiedTests=false` → `Tests run: 1, Failures: 0`。
Run（Grep 工具，范围 `springai-agent-demo/src`）：`SessionDemoSupport|SessionEventFilterDemo|SessionCustomEventDemo` → 无匹配。

- [ ] **Step 6: 变异确认**

把 `SessionBasicsDemo` 里 `.payload("percent", 20)` 改成 `30` → 红；改回确认绿。

- [ ] **Step 7: Commit**

```bash
git add -A springai-agent-demo/src
git commit -m "refactor: 第 7 课进阶——直接用 SessionService，合并自定义事件；删 SessionDemoSupport"
```

---

### Task 7: 模块 README 重写 + 真机输出

**Files:**
- Modify: `springai-agent-demo/README.md`（整文件重写：第 1–35 行改清单表，第 36–467 行换成新课程部分，第 469 行起只改编号）

- [ ] **Step 1: 全量测试并打包**

Run: `mvn -pl springai-agent-demo -am test` → Expected: `BUILD SUCCESS`，agent-demo 全绿、失败 0。
Run: `mvn -pl springai-agent-demo -am package -DskipTests -q` → Expected: 无输出。

- [ ] **Step 2: 真机跑五课，输出落到 /tmp**

```bash
. ~/.secrets && export DEEPSEEK_API_KEY; [ -n "${DEEPSEEK_API_KEY:-}" ] && echo key-ok || echo key-missing
for n in 3 4 5 6 7; do printf "$n\n" | java -jar springai-agent-demo/target/springai-agent-demo.jar > /tmp/session-lesson-$n.txt 2>&1; done
```

Expected: `key-ok`（若是 `key-missing`：**停下报告，不许编造输出**）。然后 Read 五个文件，核对：第 3 课答 2 含「Java」；
第 4 课「模型拿到历史」为 0/2/4/4/4、末尾 10 条事件；第 5 课条数为 2/2、4/4、6/6、9/4、11/6；第 6 课答含「海棠」；
第 7 课 4 条事件 + 2 条进度。

- [ ] **Step 3: 重写 README（分两批写入）**

批次一（Write）：第 1–35 行——运行说明第 9 行改「示例 7 不调模型，没有 key 也能跑」；示例清单表 3–7 行改为新标题
（`SessionBasicsDemo` 的关键类列对应第 7 课）与一句话「你将学到」，8–12 行只改编号；第 33 行「示例 3–8」→「示例 3–7」。
接着是新课程部分：

- `## 会话（Session）课程：示例 3–7`：两句话（以用为主线；第 3 课三步接入，之后每遇到一个问题多加一两行）+ 五列总表
  （课 | 遇到的问题 | 多加的代码 | 调模型 | 官方页链接：`chat-client.html` / `event-filter.html` / `compaction.html` / `recall.html` / `concepts.html`）。
- 第 3、7 课：`## 示例 N 详解：<标题>` → 一句目标 → 完整 `run()`（含 `ask()`，与源码一致）→ 真实输出（标「节选」）→ 要点 ≤ 3 条
  （第 3 课：会话 id 怎么来 / 内存仓库重启即丢、落库见 boot-demo 示例 4 / 事件 = 一条消息 + id + 时间戳）。
- 第 4–6 课：一句目标 → 只贴「建服务 + advisors 配置 + 一次提问」→ 输出（≤ 12 行，重复事件用「…」）→ 要点 ≤ 3 条
  （第 4 课：小数字是为了演示 / 窗口按整回合切，不会把工具调用和结果拆开；第 5 课：可见 = `EventFilter.active()` /
  被压缩的仍在会话里 / 延伸三行代码配 `ChatModelSummarizer` + 两句话「多一次模型调用，被压缩的回合变成一条摘要留在可见部分」；
  第 6 课：`.sessionIdInToolContext(true)` 不能省 / 搜回来的是摘录，旧内容不回到可见部分）。
- 第 7 课要点：自己类型的事件不进 prompt；想知道「进行到哪了」取最后一条；日志只追加。

批次二（Edit 追加）：原第 469–672 行原样搬入，只改编号——`## 示例 10 详解` → `## 示例 9 详解`、其内「见示例 6」→「见示例 5」；
`## 示例 11` → `## 示例 10`；`## 示例 12` → `## 示例 11`、其内「菜单 12」→「菜单 11」、「同示例 11」→「同示例 10」；
`## 示例 13` → `## 示例 12`、其内「菜单 13」→「菜单 12」。

- [ ] **Step 4: 自检 README**

Grep（范围 `springai-agent-demo/README.md`）：`示例 13|示例 3–8|六课|harness|merge|synthetic|pinnedEventIds|describeEvent|SessionDemoSupport|SessionEventFilterDemo|SessionCustomEventDemo|arg0|-parameters`
→ Expected: 无匹配。课程部分（从 `## 会话（Session）课程` 到 `## 示例 9 详解` 之前）≤ 180 行。

- [ ] **Step 5: Commit**

```bash
git add springai-agent-demo/README.md
git commit -m "docs: 会话课程 README 重写——以用为主线，每课目标+代码+输出+要点"
```

---

### Task 8: 根 README 与 AGENTS.md 同步

**Files:**
- Modify: `README.md`（第 32、84–92、98–103 行）
- Modify: `AGENTS.md`（模块表 `springai-agent-demo` 一行）

- [ ] **Step 1: 改根 README**

第 32 行「会话课程六课（会话基础 / 事件过滤 / 接入 ChatClient / 压缩 / 召回 / 自定义事件，即 Session Memory）」→
「会话课程五课（三步接入 / 只带最近 N 条 / 压缩 / 召回 / 进阶直接用 SessionService，即 Session Memory）」。
第 84 行示例 2「留着与示例 5 对照」→「示例 3」；第 85–90 行六行换成 3–7 五行（标题与一句话同学块 README 清单表，
第 7 课标「进阶，不需要 key」）；第 91–92 行示例 9、10 → 8、9；第 98–100 行示例 11–13 → 10–12；
第 102–103 行改为「示例 3–7 是一门以用为主线的小课：第 3 课三步接入，之后每遇到一个问题多加一两行配置（详见模块 README）。」

- [ ] **Step 2: 改 AGENTS.md**

模块表 `springai-agent-demo` 一行：「会话课程六课（会话基础 / 事件过滤 / 接入 ChatClient / 压缩 / 召回 / 自定义事件，即 Session Memory；
按官方文档页序；第 3、4、8 课不调模型）」→「会话课程五课（三步接入 / 只带最近 N 条 / 压缩 / 召回 / 进阶直接用 SessionService，
即 Session Memory；以用为主线；第 7 课不调模型）」。

- [ ] **Step 3: 自检 + Commit**

Grep（范围根目录 `README.md`、`AGENTS.md`）：`六课|事件过滤|会话基础|第 3、4、8 课` → 无匹配。
Run: `git status --short` → 只有这两个文件。

```bash
git add README.md AGENTS.md
git commit -m "docs: 根 README 与 AGENTS.md 同步会话课程五课"
```

---

### Task 9: 全量验证与合并

- [ ] **Step 1: 全量测试**

Run: `mvn -pl springai-agent-demo -am test` → Expected: `BUILD SUCCESS`，Failures 0、Errors 0。
Run: `mvn -DskipTests package -q` → Expected: 无输出（整仓可打包）。

- [ ] **Step 2: 工作树干净后合并**

Run: `git status --short` → 无输出。
Run: `git checkout main && git merge --no-ff feature/session-course-simplify -m "merge: feature/session-course-simplify —— 会话课程瘦身：以用为主线，五课，代码只留用法"`
Expected: `Merge made by the 'ort' strategy.`

- [ ] **Step 3: 更新记忆 `project_session_memory_demo.md`**

把「现行菜单」段改为 2026-12-15 第三轮：五课（3 三步接入 / 4 只带最近 N 条 / 5 压缩 / 6 召回 / 7 进阶直接用 SessionService），
菜单 12 项；保留「写测试的坑」一段里仍然成立的条目（① payload 迭代序、④ COMPACTION 事件无消息、⑤ arg0），
删掉已不存在的 `SessionDemoSupport` / `describeEvent` 相关叙述；`MEMORY.md` 第 61 行索引同步。
