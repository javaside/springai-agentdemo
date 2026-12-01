# /goal 暂停 · 恢复 · 跨会话持久化 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 给 `/goal` 加真正的暂停（`/goal-pause`）、恢复（`/goal-resume`）、停止（`/goal-stop`）命令；goal 快照落 Session metadata；`-c` / `/resume` / `/fork` 恢复出未完成的 goal 为 `PAUSED(RESTORED)`，一条命令接着跑。

**Architecture:** 状态机层 `GoalManager` 新增四个转移方法（`pauseByCommand` / `resume` / `reset` / `restoreFrom`）+ 每次真实变化后锁外落盘（快照 `GoalPersistentState` record ⇄ JSON，挂 `Session.metadata()["codetui.goal"]`）；装配层在 `CodingAgent.switchContext` 与 `CodeTuiApplication` 的 `-c` 路径调 `restoreFrom`；View 层加三条补全菜单项、把 Esc 分支的取消体抽成共用方法、裸 `/goal` 改多行进 scrollback。全部叠加在原 goal spec 的状态机之上，Esc 两级语义不动。

**Tech Stack:** Java 17、Spring AI 2.1.0 session（`Session` / `SessionRepository` / `SessionService`，`Session` 只有 id / createdAt / expiresAt / metadata 四字段）、Jackson 3（`tools.jackson.databind.ObjectMapper`，同 `FileSessionRepository`）、Logback `ListAppender`（日志断言）、JUnit 5 + 既有 View 测试装置（`setInputForTest` / `feedKeyForTest` / `tickForTest` / `pollPending`）。

**Spec:** `docs/superpowers/specs/2026-11-28-code-tui-goal-pause-resume-design.md`（基线：`docs/superpowers/specs/2026-09-23-code-tui-goal-design.md`）

## Global Constraints

- 语言级别锁 17；不引入新依赖。
- 单测命令：`mvn -pl springai-code-tui -am test -Dtest='<TestClass>' -Dsurefire.failIfNoSpecifiedTests=false`；全量：`mvn -pl springai-code-tui -am test`。禁止整仓 `mvn test`。
- 每条测试先看到红再最小实现到绿；每个 Task 一个提交，`type: 说明` 前缀、正文中文；功能与其测试同一提交。
- 分支 `feature/goal-pause-resume`（从 `main` 切），不直接提交 `main`；全部完成后 `--no-ff` 合并。
- 注释写**为什么**（含被绕过的坑与实测证据），密度、命名照同文件。
- 预期 WARN 必须断言：code-tui 走 `logback-classic`，用 `ListAppender`（照 `ModelPreferenceTest:122-132`），不许裸静音。
- 文案以 spec §3 为准；View 测试断言「含子串」级行为，不钉逐字（`CodeTuiViewGoalCommandTest` 既有口径）。
- 硬约束：`COMMANDS` 里 `/goal` 必须排在 `/goal-pause` 之前（前缀匹配首个高亮，`CodeTuiView.java:410` 同坑）。
- 硬约束：`persistIfBound` 对 `INACTIVE` 一律不写不删（spec §5.3）；Session 不存在 → `debug` 跳过、不打 WARN。
- 硬约束：`switchContext` 顺序 = `reset()` → 换 `sessionId` → `restoreFrom(sessionId)`（spec §5.4）。
- 路径前缀：下文 `main/` = `springai-code-tui/src/main/java/io/github/javaside/springai/codetui/`，`test/` = `springai-code-tui/src/test/java/io/github/javaside/springai/codetui/`。

## Review Focus

1. **`/goal-pause` 时在飞的是用户回合（不是自动轮）**：仍取消并暂停（spec「真停」）——Task 5 `pauseCancelsInFlightTurnEvenWhenUserTurn`。
2. **`/goal-pause` 后取消尚未完成（仍 busy）就 `/goal-resume`**：pending 置位，空闲批才派发，恰派一次——Task 5 `resumeWhileBusyWaitsForIdleThenDispatchesOnce`。
3. **metadata 里是未来版本 `"v":2`**：当无快照（INACTIVE、不崩、不升 WARN）——Task 3 `futureVersionTreatedAsAbsentWithoutWarn`。
4. **快照 `condition` 为空/全空白**：坏快照 → INACTIVE + 一行 WARN——Task 3 `corruptOrBlankSnapshotIsInactiveWithWarn`。
5. **`PAUSED(RESTORED)` 上 `/goal-stop`**：→ `CLEARED` 并落盘，再恢复会话不出恢复提示行——Task 3 `stopAfterRestorePersistsTerminal` + Task 4 `terminalRestoredPrintsNoGoalLine`。

---

### Task 1: PauseReason + GoalManager 暂停 / 恢复 / 重置（纯状态机）

**Files:**
- Modify: `main/agent/goal/PauseReason.java`
- Modify: `main/agent/goal/GoalManager.java:241-335`（暂停/恢复段与 `onUserDispatch`）+ 类注释转移表
- Test: `test/agent/goal/GoalManagerPauseResumeTest.java`（新建）

**Interfaces:**
- Produces:
  - `enum PauseReason { ESC, STALLED, ERROR, EVALUATOR, PROTOCOL, COMMAND, RESTORED }`
  - `public void GoalManager.pauseByCommand()` — RUNNING→PAUSED(COMMAND)，清 pending/deadline；其余 no-op 不推版本
  - `public void GoalManager.resume()` — PAUSED(任意原因)→RUNNING，四族计数清零，`autoTurnPending=true`，`gapDeadlineEpochMs=null`；其余 no-op
  - `public void GoalManager.reset()` — 任意态→INACTIVE，epoch 换代，清 pending/deadline/evalInFlight/pauseReason/condition；**不落盘**（Task 2 兑现）
  - `GoalManager.onUserDispatch`：`PAUSED(RESTORED)` 上只推进 `dispatchSerial`，不回 RUNNING、不清计数

- [ ] **Step 0: 建分支并提交 spec + 本计划**

  ```bash
  git checkout -b feature/goal-pause-resume
  git add docs/superpowers/specs/2026-11-28-code-tui-goal-pause-resume-design.md docs/superpowers/plans/2026-11-28-code-tui-goal-pause-resume.md
  git commit -m "docs: /goal 暂停·恢复·跨会话持久化设计稿与实施计划"
  ```

- [ ] **Step 1: 写失败测试 `GoalManagerPauseResumeTest`**

  装置照 `GoalManagerStateTest`：`cfg()` = `new GoalConfig(25, 3, 5_000_000L, 0, 2, 2, 3, 60, "")`；`new GoalManager(cfg(), null)`。verdict 构造照 `GoalManagerStateTest:70`：`new GoalVerdict(GoalVerdict.Outcome.UNSATISFIED, "r", false, null, "raw")`。

  ```java
  @Test void pauseByCommandFromRunning() {
      GoalManager gm = new GoalManager(cfg(), null);
      gm.activate("g");
      long v = gm.uiVersion();
      gm.pauseByCommand();
      assertEquals(GoalPhase.PAUSED, gm.phase());
      assertEquals(PauseReason.COMMAND, gm.snapshot().pauseReason());
      assertFalse(gm.hasAutoTurnPending()); assertNull(gm.gapDeadlineEpochMs());
      assertTrue(gm.uiVersion() > v);
  }

  @Test void pauseByCommandNoOpOutsideRunning() {
      GoalManager gm = new GoalManager(cfg(), null);
      gm.pauseByCommand();                                   // INACTIVE
      assertEquals(GoalPhase.INACTIVE, gm.phase());
      gm.activate("g"); gm.pauseByCommand(); long v = gm.uiVersion();
      gm.pauseByCommand();                                   // PAUSED 重复
      assertEquals(PauseReason.COMMAND, gm.snapshot().pauseReason());
      assertEquals(v, gm.uiVersion(), "no-op 不推版本");
  }

  @Test void escDoesNotUpgradeCommandOrRestoredPause() {
      for (PauseReason r : List.of(PauseReason.COMMAND, PauseReason.RESTORED)) {
          GoalManager gm = new GoalManager(cfg(), null);
          gm.activate("g"); gm.pause(r);                     // 包内 pause(reason)，同包测试可调
          gm.pauseByEsc();
          assertEquals(GoalPhase.PAUSED, gm.phase(), r + " 上 Esc 不升级为 CANCELLED");
      }
  }

  @Test void resumeFromEveryPauseReasonResetsCountersAndPendsTurn() {
      for (PauseReason r : PauseReason.values()) {
          GoalManager gm = new GoalManager(cfg(), null);
          gm.activate("g"); gm.pause(r);
          long v = gm.uiVersion();
          gm.resume();
          assertEquals(GoalPhase.RUNNING, gm.phase(), r.name());
          assertNull(gm.snapshot().pauseReason());
          assertEquals(0, gm.snapshot().stalledStreak());
          assertTrue(gm.hasAutoTurnPending(), r + " → resume 必须立刻排自动轮");
          assertNull(gm.gapDeadlineEpochMs(), "resume 无倒计时");
          assertTrue(gm.uiVersion() > v);
      }
  }

  @Test void resumeNoOpOutsidePaused() {
      GoalManager gm = new GoalManager(cfg(), null);
      gm.resume();                                           // INACTIVE
      assertEquals(GoalPhase.INACTIVE, gm.phase());
      gm.activate("g"); long v = gm.uiVersion();
      gm.resume();                                           // RUNNING
      assertEquals(v, gm.uiVersion(), "RUNNING 上 resume 是 no-op");
      gm.terminate(GoalPhase.SATISFIED); v = gm.uiVersion();
      gm.resume();                                           // 终态
      assertEquals(GoalPhase.SATISFIED, gm.phase()); assertEquals(v, gm.uiVersion());
  }

  @Test void resumedTurnUsesAutoPromptAndCounts() {
      GoalManager gm = new GoalManager(cfg(), null);
      gm.activate("迁移完成且测试全绿");
      gm.takeAutoTurn();                                    // 首轮：turnsUsed=1（不先发轮，beginEvaluation 会因 pending 返回 -1）
      gm.beginEvaluation();
      gm.onVerdict(gm.currentEpoch(), new GoalVerdict(GoalVerdict.Outcome.UNSATISFIED,
              "还差两个模块", false, "✓ A ✗ B", "raw"));
      gm.pauseByCommand();
      gm.resume();
      String p = gm.takeAutoTurn();
      assertEquals(2, gm.snapshot().turnsUsed(), "首轮 1 + resume 轮 1");
      assertTrue(p.contains("迁移完成且测试全绿") && p.contains("还差两个模块") && p.contains("✓ A ✗ B"));
  }

  @Test void resumeAtMaxTurnsEndsImmediately() {
      GoalManager gm = new GoalManager(new GoalConfig(1, 3, 0L, 0, 2, 2, 3, 60, ""), null);   // maxTurns=1
      gm.activate("g"); gm.takeAutoTurn();                   // 用掉唯一一轮
      gm.pause(PauseReason.ESC); gm.resume();
      assertNull(gm.takeAutoTurn());
      assertEquals(GoalPhase.MAX_TURNS, gm.phase(), "恢复时轮数已满 → 决策点直接终态");
  }

  @Test void restoredPauseIgnoresPlainUserMessage() {
      GoalManager gm = new GoalManager(cfg(), null);
      gm.activate("g"); gm.pause(PauseReason.RESTORED);
      gm.onUserDispatch();
      assertEquals(GoalPhase.PAUSED, gm.phase(), "RESTORED 只认 /goal-resume");
      assertEquals(PauseReason.RESTORED, gm.snapshot().pauseReason());
      assertFalse(gm.hasAutoTurnPending());
      gm.resume();
      assertEquals(GoalPhase.RUNNING, gm.phase());
  }

  @Test void resetGoesInactiveAndChangesEpoch() {
      GoalManager gm = new GoalManager(cfg(), null);
      gm.activate("g"); long e1 = gm.currentEpoch();
      gm.reset();
      assertEquals(GoalPhase.INACTIVE, gm.phase());
      assertNull(gm.snapshot().condition()); assertFalse(gm.hasAutoTurnPending());
      gm.onVerdict(e1, new GoalVerdict(GoalVerdict.Outcome.SATISFIED, "迟到", false, null, "raw"));
      assertEquals(GoalPhase.INACTIVE, gm.phase(), "旧代回调作废");
      assertTrue(gm.currentEpoch() > e1);
  }
  ```

- [ ] **Step 2: 跑测试确认红**

  Run: `mvn -pl springai-code-tui -am test -Dtest='GoalManagerPauseResumeTest' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: 编译失败——`COMMAND` / `RESTORED` / `pauseByCommand` / `resume` / `reset` 不存在。

- [ ] **Step 3: 实现**

  - `PauseReason`：追加 `COMMAND`（javadoc：用户 `/goal-pause`，与 ESC 同为用户主动、仅来源不同，Esc 不升级）与 `RESTORED`（javadoc：跨会话恢复落下的暂停态，仅 `restoreFrom` 设置；发普通消息不恢复）。
  - `pauseByCommand()`：照 `pauseByEsc` 第一级结构——锁内 `phase == RUNNING` → `pauseLocked(PauseReason.COMMAND)` + `changed()`，否则 return；锁外 `publish`。
  - `resume()`：锁内 `phase != PAUSED` → return；否则 `phase = RUNNING; pauseReason = null; stalledStreak = errorStreak = evalFailures = protocolFailures = 0; autoTurnPending = true; gapDeadlineEpochMs = null; changed()`；锁外 publish。javadoc 写明「置 pending 而非直接 dispatch：派发只在 UI 线程空闲批（红线不变），与 activate 首轮同机制、决策点复检天然复用」。
  - `reset()`：锁内无条件 `phase = INACTIVE; pauseReason = null; condition = null; autoTurnPending = false; gapDeadlineEpochMs = null; evalInFlight = false; epoch = goalIds.incrementAndGet(); changed()`；锁外 publish；`log.info("goal 已重置（换会话），旧会话快照保留")`。类注释转移表补 COMMAND / RESTORED / resume / reset 四行。
  - `onUserDispatch`：在 `dispatchSerial++` 之后、`if (phase == GoalPhase.PAUSED)` 之前插入 `if (phase == GoalPhase.PAUSED && pauseReason == PauseReason.RESTORED) return;`，注释引 spec §3.4（`-c` 回来随口一句不能把循环带起来）。

- [ ] **Step 4: 跑测试确认绿**

  Run: 同 Step 2。Expected: PASS（9 条）。
  再跑 `GoalManagerStateTest`、`GoalManagerFuseTest`、`GoalManagerPromptTest` 确认既有状态机测试不受影响。

- [ ] **Step 5: 变异测试（Esc 不升级）**

  把 `pauseByEsc` 第二级条件改成 `phase == GoalPhase.PAUSED`（去掉 `&& pauseReason == PauseReason.ESC`）→ 跑 `escDoesNotUpgradeCommandOrRestoredPause` 应红；改回，确认绿。

- [ ] **Step 6: Commit**

  ```bash
  git add springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/goal/PauseReason.java \
          springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/goal/GoalManager.java \
          springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/goal/GoalManagerPauseResumeTest.java
  git commit -m "feat: goal 状态机增加命令暂停/恢复/重置（PAUSED(COMMAND)、RESTORED 不认普通消息）"
  ```

---

### Task 2: 快照序列化 + 落盘（`persistIfBound`）

**Files:**
- Create: `main/agent/goal/GoalPersistentState.java`
- Modify: `main/agent/goal/GoalManager.java`（`publish` 尾部挂钩；新字段 `persistLock`；`captureLocked` / `applyLocked`；`persistIfBound`）
- Test: `test/agent/goal/GoalPersistenceTest.java`（新建）

**Interfaces:**
- Consumes: Task 1 的 `reset()`。
- Produces:
  - `public record GoalPersistentState(int v, String condition, GoalPhase phase, PauseReason pauseReason, int turnsUsed, int stalledStreak, int errorStreak, int evalFailures, int protocolFailures, String stateLedger, String lastEvalReason, String lastSummary, Instant activatedAt, long tokenSpent, List<GoalStateSnapshot.GoalEvalTrace> evalTraces, List<GoalTurnRecord> history)`，常量 `METADATA_KEY = "codetui.goal"`、`VERSION = 1`，方法 `String toJson()`、`static GoalPersistentState fromJson(String)`（坏 JSON → `null`；**不校验版本**，版本门在 Task 3 的 `restoreFrom` 里按级别分诊）
  - `GoalPersistentState GoalManager.captureLocked()`（包内，须持监视器；`applyLocked` 在 Task 3 实现）
  - `void GoalManager.persistIfBound()`（包内，测试直调）；只需 `sessionRepository` + `sessionIdSupplier` 已 bind（`bindSession(null, repo, supplier)` 即可），`sessionService` 与落盘无关
  - `publish(version > 0)` 末尾（listener 通知之后）自动调 `persistIfBound()`

- [ ] **Step 1: 写失败测试 `GoalPersistenceTest`**

  真仓库 `FileSessionRepository` + `@TempDir`；装置：

  ```java
  class GoalPersistenceTest {
      static GoalConfig cfg() { return new GoalConfig(25, 3, 5_000_000L, 0, 2, 2, 3, 60, ""); }

      @TempDir Path dir;
      FileSessionRepository repo;
      GoalManager gm;

      @BeforeEach void bind() {
          repo = new FileSessionRepository(dir);
          gm = new GoalManager(cfg(), null);
          gm.bindSession(null, repo, () -> "s1");          // 落盘只需 repo + supplier
      }

      /** 生产里 Session 由首回合 SessionMemoryAdvisor.findOrCreate 创建；测试先建。 */
      void ensureSession(String sid) {
          repo.saveIfAbsent(Session.builder().id(sid).createdAt(Instant.now()).expiresAt(null).build());
      }

      GoalPersistentState stored(String sid) {
          Session s = repo.findById(sid);
          Object raw = (s == null || s.metadata() == null) ? null : s.metadata().get(GoalPersistentState.METADATA_KEY);
          return raw == null ? null : GoalPersistentState.fromJson(raw.toString());
      }

      GoalVerdict unsat(String reason, String ledger) {
          return new GoalVerdict(GoalVerdict.Outcome.UNSATISFIED, reason, false, ledger, "raw");
      }
  ```

  测试：

  ```java
  @Test void everyChangePersistsLatestSnapshot() {
      ensureSession("s1");
      gm.activate("迁移完成");
      assertEquals(GoalPhase.RUNNING, stored("s1").phase());
      gm.pauseByCommand();
      assertEquals(PauseReason.COMMAND, stored("s1").pauseReason());
      gm.resume();
      assertEquals(GoalPhase.RUNNING, stored("s1").phase());
      gm.recordTurnMaterial(new GoalTurnMaterial("做了 A", 2, null));
      gm.beginEvaluation();
      gm.onVerdict(gm.currentEpoch(), unsat("还差 B", "✓ A ✗ B"));
      GoalPersistentState s = stored("s1");
      assertEquals(0, s.turnsUsed());                       // 尚未 takeAutoTurn
      assertEquals("还差 B", s.lastEvalReason()); assertEquals("✓ A ✗ B", s.stateLedger());
      assertEquals(1, s.evalTraces().size()); assertEquals(1, s.history().size());
      gm.terminate(GoalPhase.SATISFIED);
      assertEquals(GoalPhase.SATISFIED, stored("s1").phase());
  }

  @Test void roundTripPreservesEveryField() {
      ensureSession("s1");
      gm.activate("迁移完成");
      gm.recordTurnMaterial(new GoalTurnMaterial("x".repeat(3000), 3, "插话原文"));
      gm.beginEvaluation();
      gm.onVerdict(gm.currentEpoch(), unsat("r", "ledger"));
      GoalPersistentState expected;
      synchronized (gm) { expected = gm.captureLocked(); }
      GoalPersistentState actual = stored("s1");
      assertEquals(expected, actual);                       // record 逐字段相等（含 history 截尾 ≤2000）
  }

  @Test void inactiveNeverPersistsOrDeletesKey() {
      ensureSession("s1");
      gm.activate("旧 goal"); gm.pauseByCommand();
      GoalPersistentState before = stored("s1");
      assertNotNull(before);
      gm.reset();
      gm.persistIfBound();                                   // 模拟 switchContext 窗口里的迟到落盘
      assertEquals(before, stored("s1"), "INACTIVE 不得写、不得删键");
  }

  @Test void absentSessionIsSilent() {
      ch.qos.logback.classic.Logger logger =
              (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(GoalManager.class);
      ListAppender<ILoggingEvent> appender = new ListAppender<>(); appender.start(); logger.addAppender(appender);
      try {
          gm.activate("g"); gm.takeAutoTurn();              // Session 尚不存在（生产：首回合才 findOrCreate）
          assertNull(repo.findById("s1"), "不得替 advisor 创建 Session");
          assertTrue(appender.list.stream().noneMatch(e -> e.getLevel().isGreaterOrEqual(ch.qos.logback.classic.Level.WARN)),
                  "Session 缺席是常态路径，不得 WARN:" + appender.list);
      } finally { logger.detachAppender(appender); }
  }

  @Test void repositoryFailureWarnsAndKeepsState() {
      ensureSession("s1");
      GoalManager g = new GoalManager(cfg(), null);
      g.bindSession(null, new ForwardingRepo(repo, s -> { throw new RuntimeException("boom"); }), () -> "s1");
      ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(GoalManager.class);
      ListAppender<ILoggingEvent> appender = new ListAppender<>(); appender.start(); logger.addAppender(appender);
      try {
          g.activate("g");
          assertEquals(GoalPhase.RUNNING, g.phase(), "落盘失败不伤状态机");
          assertEquals(1, appender.list.stream().filter(e -> e.getLevel() == ch.qos.logback.classic.Level.WARN
                  && e.getFormattedMessage().contains("落盘失败")).count(), "恰一行 WARN:" + appender.list);
          assertNull(stored("s1"));
      } finally { logger.detachAppender(appender); }
  }

  @Test void staleWriteCannotOverwriteNewerSnapshot() throws Exception {
      ensureSession("s1");
      CountDownLatch enteredSave = new CountDownLatch(1), release = new CountDownLatch(1);
      AtomicBoolean armed = new AtomicBoolean(false);
      ForwardingRepo fr = new ForwardingRepo(repo, s -> {
          if (armed.getAndSet(false)) { enteredSave.countDown(); awaitQuietly(release); }
      });
      GoalManager g = new GoalManager(cfg(), null);
      g.bindSession(null, fr, () -> "s1");
      g.activate("g");
      g.takeAutoTurn();                                      // turnsUsed=1，首轮落盘已完成
      g.beginEvaluation();                                   // 评估在飞；这一步自己也落盘，必须在武装钩子之前做
      long epoch = g.currentEpoch();
      armed.set(true);
      Thread a = new Thread(() -> g.onVerdict(epoch, unsat("r", null)));   // 评估线程：UNSAT → pending，落盘卡在 save
      a.start();
      assertTrue(enteredSave.await(5, TimeUnit.SECONDS));
      Thread b = new Thread(g::takeAutoTurn);                // UI 线程：turnsUsed=2，落盘应卡在 persistLock
      b.start();
      awaitUntil(() -> g.snapshot().turnsUsed() == 2);       // B 已改状态（尚未写盘）
      release.countDown();
      a.join(5_000); b.join(5_000);
      assertEquals(2, stored("s1").turnsUsed(), "旧快照不得覆盖新状态（A 的 turnsUsed=1 若后写即红）");
  }

  @Test void fromJsonRejectsBadJson() {
      assertNull(GoalPersistentState.fromJson("{not json"));
      assertNull(GoalPersistentState.fromJson("null"));
  }
  ```

  测试内两个助手（放同文件）：
  - `ForwardingRepo implements HistoryRewritingRepository`：全部方法转发给构造传入的 `FileSessionRepository`，唯 `save(Session)` 先调 `Consumer<Session> hook` 再转发；`awaitQuietly(latch)` = `latch.await(5, SECONDS)` 吞 `InterruptedException`。
  - `awaitUntil(BooleanSupplier)`：≤5s 轮询 10ms。

- [ ] **Step 2: 跑测试确认红**

  Run: `mvn -pl springai-code-tui -am test -Dtest='GoalPersistenceTest' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: 编译失败（`GoalPersistentState` / `captureLocked` / `persistIfBound` 不存在）。

- [ ] **Step 3: 实现 `GoalPersistentState`**

  record + 两个常量 + 静态 `ObjectMapper MAPPER = new ObjectMapper()`（`tools.jackson.databind`，同 `FileSessionRepository:52`）。
  `toJson()` = `MAPPER.writeValueAsString(this)`；`fromJson` 捕获 `RuntimeException` 返回 `null`（不做版本判断——未来版本要按 `debug` 分诊、坏 JSON 按 `warn`，两者由 Task 3 的 `restoreFrom` 区分）。类注释：为何挂 metadata 不进事件流（spec §4.3 一句话）+ 为何 history 入盘。

- [ ] **Step 4: 实现 `GoalManager` 落盘**

  ```java
  private final Object persistLock = new Object();   // 锁序 persistLock → this；别处不存在反向持锁

  GoalPersistentState captureLocked() {               // 须持监视器
      return new GoalPersistentState(GoalPersistentState.VERSION, condition, phase, pauseReason, turnsUsed,
              stalledStreak, errorStreak, evalFailures, protocolFailures, stateLedger, lastEvalReason, lastSummary,
              activatedAt, spentLocked(), List.copyOf(evalTraces), List.copyOf(history));
  }

  void persistIfBound() {
      var repo = sessionRepository; var sidSup = sessionIdSupplier;
      if (repo == null || sidSup == null) return;
      synchronized (persistLock) {
          GoalPersistentState snap; String sid;
          synchronized (this) {                          // 落盘时刻现取（不是变更时取）
              if (phase == GoalPhase.INACTIVE) return;   // INACTIVE 一律不写不删（spec §5.3 窗口）
              sid = sidSup.get(); snap = captureLocked();
          }
          if (sid == null) return;
          try {
              Session cur = repo.findById(sid);
              if (cur == null) { log.debug("goal 快照跳过：session {} 尚未创建", sid); return; }
              Map<String, Object> meta = new HashMap<>(cur.metadata() == null ? Map.of() : cur.metadata());
              meta.put(GoalPersistentState.METADATA_KEY, snap.toJson());
              repo.save(Session.builder().id(sid).createdAt(cur.createdAt()).expiresAt(cur.expiresAt())
                      .metadata(Map.copyOf(meta)).build());
          } catch (RuntimeException e) {
              log.warn("goal 快照落盘失败（session={}）：{}", sid, e.toString());
          }
      }
  }
  ```

  `spentLocked()` = 锁内预算口径的 spent（现有 `snapshot()` 与 `budgetExceededLocked` 的同一算式，抽成私有方法两处复用）。
  `publish(long version)` 末尾追加 `if (version > 0) persistIfBound();`（listener 之后；注释引 spec §5.3 线程契约）。

- [ ] **Step 5: 跑测试确认绿**

  Run: 同 Step 2。Expected: PASS（7 条）。若 `staleWriteCannotOverwriteNewerSnapshot` 超时，先查 `ForwardingRepo.save` 是否在 `hook` 后仍转发（否则 A 的首轮写盘缺失、`stored` 为 null）。

- [ ] **Step 6: 变异测试（两处）**

  (a) 删掉 `persistIfBound` 里的 `synchronized (persistLock)` → `staleWriteCannotOverwriteNewerSnapshot` 应红；
  (b) 删掉 `if (phase == INACTIVE) return;` → `inactiveNeverPersistsOrDeletesKey` 应红（`reset()` 走 publish 会写 INACTIVE 快照，`stored` 与 `before` 不等）。
  两处改回，确认绿。

- [ ] **Step 7: Commit**

  ```bash
  git add springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/goal/GoalPersistentState.java \
          springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/goal/GoalManager.java \
          springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/goal/GoalPersistenceTest.java
  git commit -m "feat: goal 快照落 Session metadata（每次变化锁外同步写、INACTIVE 不落、persistLock 防旧覆盖新）"
  ```

---
### Task 3: `restoreFrom` + token 结转

**Files:**
- Modify: `main/agent/goal/GoalManager.java`（`restoreFrom`、`applyLocked`、`carriedSpent`、`snapshot()` / `budgetExceededLocked()` 的 spent 含结转）
- Test: `test/agent/goal/GoalPersistenceTest.java`（扩展）

**Interfaces:**
- Consumes: Task 2 的 `captureLocked` / `persistIfBound` / `GoalPersistentState.fromJson`。
- Produces:
  - `public boolean GoalManager.restoreFrom(String sessionId)` — 读 `metadata["codetui.goal"]`：无键 → `false`；坏 JSON / 空白 condition → `warn` + `false`；`v != 1` → `debug` + `false`；非终态快照 → 锁内置 `PAUSED(RESTORED)`、清 pending/deadline/evalInFlight、epoch 换代、`carriedSpent = tokenSpent`、基线取当前 accumulator；终态原样；锁外 publish（publish 自动把 RESTORED 写回，幂等）→ `true`
  - `long carriedSpent`（锁内）：`spentLocked()` 返回 `carriedSpent + Δ`；`activate()` 时清零（新 goal 不背旧账）
  - `void GoalManager.applyLocked(GoalPersistentState)`（包内，须持监视器；Task 2 只建了 `captureLocked`）

- [ ] **Step 1: 写失败测试（追加到 `GoalPersistenceTest`）**

  助手：`GoalManager freshBound(String sid)` = `new GoalManager(cfg(), null)` + `bindSession(null, repo, () -> sid)`；`void putRaw(String sid, String json)` = 读 `repo.findById(sid)`、复制 metadata 并 `put(METADATA_KEY, json)`、`repo.save` 重建的 Session（照 `persistIfBound` 写法）。

  ```java
  @Test void restoreRunningSnapshotLandsPausedRestored() {
      ensureSession("s1");
      gm.activate("迁移完成");
      gm.recordTurnMaterial(new GoalTurnMaterial("做了 A", 2, null));
      gm.beginEvaluation(); gm.onVerdict(gm.currentEpoch(), unsat("还差 B", "✓ A ✗ B"));
      gm.takeAutoTurn();                                     // turnsUsed=1
      GoalManager g = freshBound("s1");
      assertTrue(g.restoreFrom("s1"));
      assertEquals(GoalPhase.PAUSED, g.phase());
      assertEquals(PauseReason.RESTORED, g.snapshot().pauseReason());
      assertEquals("迁移完成", g.snapshot().condition());
      assertEquals(1, g.snapshot().turnsUsed());
      assertFalse(g.hasAutoTurnPending()); assertNull(g.gapDeadlineEpochMs());
      GoalPersistentState expected = stored("s1");
      synchronized (g) {
          assertEquals(expected.evalTraces(), g.captureLocked().evalTraces());
          assertEquals(expected.history(), g.captureLocked().history());
      }
      assertEquals(PauseReason.RESTORED, stored("s1").pauseReason(), "恢复后写回 RESTORED（幂等）");
  }

  @Test void restorePausedSnapshotBecomesRestored() {
      ensureSession("s1"); gm.activate("g"); gm.pauseByCommand();
      GoalManager g = freshBound("s1");
      assertTrue(g.restoreFrom("s1"));
      assertEquals(PauseReason.RESTORED, g.snapshot().pauseReason(), "PAUSED(COMMAND) 恢复后统一 RESTORED");
  }

  @Test void terminalSnapshotRestoresAsIs() {
      ensureSession("s1"); gm.activate("g"); gm.terminate(GoalPhase.SATISFIED);   // lastSummary 为空即可
      GoalManager g = freshBound("s1");
      assertTrue(g.restoreFrom("s1"));
      assertEquals(GoalPhase.SATISFIED, g.phase());
      assertFalse(g.hasAutoTurnPending());
  }

  @Test void noKeyReturnsFalseAndStaysInactive() {
      ensureSession("s1");
      GoalManager g = freshBound("s1");
      assertFalse(g.restoreFrom("s1"));
      assertEquals(GoalPhase.INACTIVE, g.phase());
      assertNull(stored("s1"), "无键不得凭空写一个");
  }

  @Test void corruptOrBlankSnapshotIsInactiveWithWarn() {
      ensureSession("s1");
      putRaw("s1", "{bad json");
      ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(GoalManager.class);
      ListAppender<ILoggingEvent> appender = new ListAppender<>(); appender.start(); logger.addAppender(appender);
      try {
          GoalManager g = freshBound("s1");
          assertFalse(g.restoreFrom("s1"));
          assertEquals(GoalPhase.INACTIVE, g.phase());
          assertEquals(1, warns(appender), "坏 JSON 恰一行 WARN:" + appender.list);
          putRaw("s1", new GoalPersistentState(1, "   ", GoalPhase.RUNNING, null, 0, 0, 0, 0, 0,
                  "", "", "", Instant.now(), 0, List.of(), List.of()).toJson());
          GoalManager g2 = freshBound("s1");
          assertFalse(g2.restoreFrom("s1"), "空白 condition = 坏快照");
          assertEquals(GoalPhase.INACTIVE, g2.phase());
          assertEquals(2, warns(appender), "空白条件也一行 WARN:" + appender.list);
      } finally { logger.detachAppender(appender); }
  }

  @Test void futureVersionTreatedAsAbsentWithoutWarn() {
      ensureSession("s1");
      putRaw("s1", new GoalPersistentState(2, "g", GoalPhase.RUNNING, null, 0, 0, 0, 0, 0,
              "", "", "", Instant.now(), 0, List.of(), List.of()).toJson());
      ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(GoalManager.class);
      ListAppender<ILoggingEvent> appender = new ListAppender<>(); appender.start(); logger.addAppender(appender);
      try {
          GoalManager g = freshBound("s1");
          assertFalse(g.restoreFrom("s1"));
          assertEquals(GoalPhase.INACTIVE, g.phase());
          assertEquals(0, warns(appender), "降级打开新版本文件是可预期的，不 WARN:" + appender.list);
      } finally { logger.detachAppender(appender); }
  }

  @Test void tokenSpentCarriedIntoBudget() {
      ensureSession("s1");
      putRaw("s1", new GoalPersistentState(1, "g", GoalPhase.RUNNING, null, 3, 0, 0, 0, 0,
              "", "", "", Instant.now(), 900, List.of(), List.of()).toJson());
      TokenUsageAccumulator usage = new TokenUsageAccumulator();
      usage.record(new org.springframework.ai.chat.metadata.DefaultUsage(200, 0, 200, null, 0L, 0L));
      GoalManager g = new GoalManager(new GoalConfig(25, 3, 1_000L, 0, 2, 2, 3, 60, ""), usage);   // 预算 1000
      g.bindSession(null, repo, () -> "s1");
      assertFalse(g.budgetExceeded(), "前置：恢复前基线未取");
      assertTrue(g.restoreFrom("s1"));
      assertEquals(900, g.snapshot().tokenSpent(), "已花 = 结转 900 + 恢复后增量 0");
      usage.record(new org.springframework.ai.chat.metadata.DefaultUsage(150, 0, 150, null, 0L, 0L));
      assertEquals(1050, g.snapshot().tokenSpent());
      assertTrue(g.budgetExceeded(), "1050 ≥ 1000：结转计入预算");
  }

  @Test void restoreBumpsEpochSoLateVerdictIsDropped() {
      ensureSession("s1"); gm.activate("g");
      GoalManager g = freshBound("s1");
      g.activate("本地新 goal"); long e = g.currentEpoch();
      g.reset();
      assertTrue(g.restoreFrom("s1"));
      assertTrue(g.currentEpoch() > e);
      g.onVerdict(e, new GoalVerdict(GoalVerdict.Outcome.SATISFIED, "迟到", false, null, "raw"));
      assertEquals(GoalPhase.PAUSED, g.phase(), "旧代 verdict 作废，不得改判恢复态");
  }

  @Test void stopAfterRestorePersistsTerminal() {
      ensureSession("s1"); gm.activate("g");
      GoalManager g = freshBound("s1");
      g.restoreFrom("s1");
      g.clear("goal-stop");
      assertEquals(GoalPhase.CLEARED, g.phase());
      assertEquals(GoalPhase.CLEARED, stored("s1").phase());
  }

  @Test void forkCopiesSnapshotAndRestores() {
      ensureSession("s1");
      repo.appendEvent(SessionEvent.builder().sessionId("s1").message(new UserMessage("hi")).build());   // fork 要非空事件
      gm.activate("g");
      String forked = repo.fork("s1").orElseThrow();
      GoalManager g = freshBound(forked);
      assertTrue(g.restoreFrom(forked));
      assertEquals(PauseReason.RESTORED, g.snapshot().pauseReason(), "分叉会话继承快照，落 RESTORED");
  }
  ```

  `warns(appender)` = `appender.list.stream().filter(e -> e.getLevel() == Level.WARN).count()`。

- [ ] **Step 2: 跑测试确认红**

  Run: `mvn -pl springai-code-tui -am test -Dtest='GoalPersistenceTest' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: 编译失败（`restoreFrom` 不存在）。

- [ ] **Step 3: 实现**

  - 新字段 `private long carriedSpent;`（锁内）；`activate()` 锁内清零。
  - `spentLocked()` 改为 `carriedSpent + (Δprompt + Δcompletion)`；`snapshot()` 复用 `spentLocked()`。
  - `restoreFrom(String sessionId)`：
    1. `repo = sessionRepository`；`repo == null || sessionId == null` → `false`。
    2. `Session cur = repo.findById(sessionId)`；取 `metadata.get(METADATA_KEY)`；无 → `false`。
    3. `GoalPersistentState s = fromJson(raw)`；`s == null` → `log.warn("goal 快照损坏（session={}），按无 goal 处理", …)` → `false`；`s.v() != VERSION` → `log.debug(…版本不兼容…)` → `false`；`s.condition()` 空白 → `warn` → `false`。
    4. 锁内 `applyLocked(s)`：condition / turnsUsed / 四族计数 / stateLedger / lastEvalReason / lastSummary / activatedAt / evalTraces / history 逐项赋值；`s.phase().isTerminal()` → `phase = s.phase(); pauseReason = null`，否则 `phase = PAUSED; pauseReason = RESTORED`；`autoTurnPending = false; gapDeadlineEpochMs = null; evalInFlight = false; epoch = goalIds.incrementAndGet(); carriedSpent = s.tokenSpent(); base* = 当前 accumulator 快照; changed()`。
    5. 锁外 `publish` + `log.info("goal 已从会话 {} 恢复为 {}", sessionId, phase)` → `true`。

- [ ] **Step 4: 跑测试确认绿**

  Run: 同 Step 2。Expected: PASS（Task 2 的 7 条 + Task 3 的 10 条）。

- [ ] **Step 5: Commit**

  ```bash
  git add springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/goal/GoalManager.java \
          springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/goal/GoalPersistenceTest.java
  git commit -m "feat: goal 从会话 metadata 恢复为 PAUSED(RESTORED)（终态原样、token 结转、坏快照降级）"
  ```

---

### Task 4: 装配接线（`switchContext` / `-c`）+ 恢复提示行

**Files:**
- Modify: `main/agent/CodingAgent.java:1233-1251`（`switchContext`）
- Modify: `main/CodeTuiApplication.java:132-133`（`-c` 路径）
- Modify: `main/ui/ConversationState.java:320-354`（`replayHistory` 三参重载）
- Modify: `main/ui/CodeTuiView.java:4577-4615`（`switchToSession` 步骤 7 传快照）
- Test: `test/agent/CodingAgentGoalTest.java:96-107`（改断言 + 新增恢复用例）
- Test: `test/ui/HistoryReplayTest.java:328-362` 旁新增三例
- Test: `test/ui/GoalConcurrencyScenariosTest.java:230-234`（桩镜像）、`:404-440`（场景 ⑨ 断言）
- Test: `test/ui/CodeTuiViewSessionsPanelTest.java`（桩补 goal 侧 + 新增 1 例）

**Interfaces:**
- Consumes: Task 1 `reset()`、Task 3 `restoreFrom`。
- Produces:
  - `CodingAgent.switchContext`：`goalManager.reset()`（替代 `clear("clear-context")`）→ 换 id 等既有清理 → 末尾 `goalManager.restoreFrom(this.sessionId)`
  - `public void ConversationState.replayHistory(List<Message> messages, String header, GoalStateSnapshot restoredGoal)`：`restoredGoal == null` → 原逻辑（有痕迹打「已失效」）；`phase == PAUSED && pauseReason == RESTORED` → 打 `上次会话有未完成的 goal：<condition>（N/M 轮）— 已暂停，/goal-resume 继续 · /goal-stop 放弃`（N=`turnsUsed`，M=`GoalText.limitText(maxTurns)`）；终态 → 不打任何 goal 行。既有 1 参 / 2 参重载委托 `restoredGoal = null`。
  - `CodeTuiView.switchToSession` 步骤 7：`state.replayHistory(msgs, header, restoredGoalSnapshot())`，其中 `private GoalStateSnapshot restoredGoalSnapshot()` = `goal()` 非 null 且 `phase() != INACTIVE` 时返回 `snapshot()`，否则 `null`。
  - `CodeTuiApplication`：`GoalManager gm = a.agent().goal(); GoalStateSnapshot restored = (gm != null && gm.restoreFrom(sessionId)) ? gm.snapshot() : null;` 再 `state.replayHistory(msgs, "已恢复上次会话", restored)`。

- [ ] **Step 1: 写失败测试**

  `CodingAgentGoalTest`——改 `clearContextClearsGoal` 的断言并新增：

  ```java
  @Test void clearContextClearsGoal() {
      GoalManager gm = activatedGoal();
      CodingAgent agent = agentWith(null);
      agent.bindGoal(gm, null, null);
      assertEquals(GoalPhase.RUNNING, gm.phase(), "前置：goal 已激活");

      agent.clearContext();

      assertEquals(GoalPhase.INACTIVE, gm.phase(), "/clear 换新会话：goal 回 INACTIVE（不是 CLEARED——旧会话快照要留给 /resume）");
      assertSame(gm, agent.goal());
  }

  @Test void switchContextRestoresGoalFromTargetSession(@TempDir Path dir) {
      FileSessionRepository repo = new FileSessionRepository(dir);
      String target = "20261128T000000-target";
      repo.saveIfAbsent(Session.builder().id(target).createdAt(Instant.now()).expiresAt(null).build());
      GoalManager seed = new GoalManager(config(), null);
      seed.bindSession(null, repo, () -> target);
      seed.activate("上次没跑完的目标");                       // 落 RUNNING 快照到 target
      GoalManager gm = new GoalManager(config(), null);
      CodingAgent agent = agentWith(null);
      agent.bindGoal(gm, null, null);
      gm.bindSession(null, repo, () -> agent.sessionId());   // 7 参构造的 sessionRepository 为 null，这里补真仓库

      agent.switchContext(target);

      assertEquals(GoalPhase.PAUSED, gm.phase());
      assertEquals(PauseReason.RESTORED, gm.snapshot().pauseReason(), "reset → 换 id → restoreFrom(target) 顺序正确");
      assertEquals("上次没跑完的目标", gm.snapshot().condition());
      Session s = repo.findById(target);
      assertEquals(io.github.javaside.springai.codetui.agent.goal.GoalPersistentState.VERSION,
              io.github.javaside.springai.codetui.agent.goal.GoalPersistentState.fromJson(
                      s.metadata().get(GoalPersistentState.METADATA_KEY).toString()).v(), "RESTORED 写回落在目标会话");
  }
  ```

  `HistoryReplayTest`——照 `:350-357` 的 `drainPending` 写法新增三例：

  ```java
  @Test void restoredGoalPrintsResumeHintInsteadOfExpired() {
      ConversationState s = new ConversationState();
      GoalStateSnapshot restored = new GoalStateSnapshot(GoalPhase.PAUSED, PauseReason.RESTORED, "迁移完成", 3, 25,
              0, 0, 0, Instant.now(), List.of(), "");
      s.replayHistory(List.of(new UserMessage(GoalText.continuePrefix(1, 25) + "\n目标：迁移完成"), new AssistantMessage("做了一半")),
              "已恢复上次会话", restored);
      List<String> lines = drainPending(s);
      assertTrue(lines.stream().anyMatch(l -> l.contains("上次会话有未完成的 goal") && l.contains("迁移完成")
              && l.contains("3/25") && l.contains("/goal-resume")), "恢复提示行，实际：" + lines);
      assertTrue(lines.stream().noneMatch(l -> l.contains("已失效")), "有快照不得再说已失效，实际：" + lines);
  }

  @Test void terminalRestoredPrintsNoGoalLine() {
      ConversationState s = new ConversationState();
      GoalStateSnapshot done = new GoalStateSnapshot(GoalPhase.SATISFIED, null, "迁移完成", 3, 25,
              0, 0, 0, Instant.now(), List.of(), "全绿");
      s.replayHistory(List.of(new UserMessage(GoalText.continuePrefix(1, 25)), new AssistantMessage("ok")),
              "已恢复上次会话", done);
      assertTrue(drainPending(s).stream().noneMatch(l -> l.contains("goal")), "终态不提示，面板可查");
  }

  @Test void nullSnapshotKeepsLegacyExpiredLine() {
      ConversationState s = new ConversationState();
      s.replayHistory(List.of(new UserMessage(GoalText.continuePrefix(1, 25)), new AssistantMessage("ok")),
              "已恢复上次会话", null);
      assertTrue(drainPending(s).stream().anyMatch(l -> l.contains("已失效")), "无快照有痕迹 → 旧会话仍走已失效");
  }
  ```

  `GoalConcurrencyScenariosTest`——桩 `clearContext()` 改为 `gm.reset(); this.sessionId = "s-new";`；场景 ⑨ 的三处断言改为：
  - `:417` `assertEquals(GoalPhase.INACTIVE, gm.phase(), "/clear 换新会话：goal 回 INACTIVE")`
  - `:426` `assertEquals(GoalPhase.INACTIVE, gm.phase(), "迟到 SATISFIED 完全 no-op")`
  - `:436` `assertEquals(0, countLinesContaining(rig.sink().lines, "◎ goal 终态"), "/clear 是静默清理，不铺终态行")`

  `CodeTuiViewSessionsPanelTest`——这是 `switchToSession` 步骤 7 传快照的唯一覆盖点。既有 `SessionsStub` 补 goal 侧：字段 `final GoalManager gm = new GoalManager(GoalConfig.from(k -> null), null);`、`final FileSessionRepository repo = new FileSessionRepository(root.resolve(".codetui/sessions"));`、`List<Message> messages = List.of();`；覆写 `goal()` 返回 `gm`、`sessionMessages(id)` 返回 `messages`（接口默认返回空表，而 `replayHistory` 对空 body 直接 return，恢复行永远打不出来）、`switchContext(t)` 在既有 `switchedTo.add(t)` 之后镜像生产顺序：`gm.reset(); gm.bindSession(null, repo, () -> t); gm.restoreFrom(t);`。新增：

  ```java
  @Test
  @DisplayName("/resume 切到带 goal 快照的会话：回放头部打「未完成 goal，/goal-resume 继续」，不再说已失效")
  void enterResumeRestoresGoalAndPrintsHint(@TempDir Path root) throws IOException {
      String id = "20260101T000000-aaaaaa";
      writeSession(root, id, "修 NPE");
      FileSessionRepository repo = new FileSessionRepository(root.resolve(".codetui/sessions"));
      Session cur = repo.findById(id);
      GoalPersistentState snap = new GoalPersistentState(GoalPersistentState.VERSION, "上次的目标", GoalPhase.RUNNING, null,
              2, 0, 0, 0, 0, "", "", "", Instant.now(), 0, List.of(), List.of());
      repo.save(Session.builder().id(id).createdAt(cur.createdAt()).expiresAt(cur.expiresAt())
              .metadata(Map.of(GoalPersistentState.METADATA_KEY, snap.toJson())).build());
      SessionsStub stub = new SessionsStub(root);
      stub.messages = List.of(new UserMessage(GoalText.continuePrefix(1, 25) + "\n目标：上次的目标"), new AssistantMessage("做了一半"));
      ConversationState st = new ConversationState();
      CodeTuiView v = openPanel(st, stub, root);
      // 定位到 aaaaaa 行并回车：照 enterRestores_withRecheckAndValidation（:154-186）的 mtime 定序 + ↓ + Enter 步骤
      v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER));
      assertEquals(id, stub.switchedTo.get(stub.switchedTo.size() - 1));
      assertEquals(PauseReason.RESTORED, stub.gm.snapshot().pauseReason(), "View 切换后 goal 已从目标会话恢复");
      List<String> lines = new ArrayList<>();
      for (ConversationState.OutputLine ol; (ol = st.pollPending()) != null; ) lines.add(ol.text());
      assertTrue(lines.stream().anyMatch(l -> l.contains("上次会话有未完成的 goal") && l.contains("/goal-resume")), lines.toString());
      assertTrue(lines.stream().noneMatch(l -> l.contains("已失效")), lines.toString());
  }
  ```

  若 `writeSession` 不是经仓库写入、`repo.findById(id)` 读不出，改为直接 `repo.save(Session.builder().id(id).createdAt(now).expiresAt(null).build())` 造会话（目录同 `.codetui/sessions`）。

- [ ] **Step 2: 跑测试确认红**

  Run: `mvn -pl springai-code-tui -am test -Dtest='CodingAgentGoalTest,HistoryReplayTest,GoalConcurrencyScenariosTest,CodeTuiViewSessionsPanelTest' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: 编译失败（`replayHistory` 三参不存在）；去掉编译错误后 `clearContextClearsGoal` / `switchContextRestoresGoalFromTargetSession` / `restoredGoalPrintsResumeHintInsteadOfExpired` 红。

- [ ] **Step 3: 实现**

  - `CodingAgent.switchContext`：`goalManager.clear("clear-context")` → `goalManager.reset()`；方法末尾（`todoReminder.reset()` 之后）加 `if (goalManager != null) goalManager.restoreFrom(this.sessionId);`，注释写明顺序不可反（先换 id 再恢复，落盘才落在目标会话；旧会话快照不清）。
  - `ConversationState`：新增三参 `replayHistory`，原两参方法体搬进去；`synchronized` 块内 goal 行分诊：`restoredGoal != null && restoredGoal.phase() == PAUSED && restoredGoal.pauseReason() == RESTORED` → 恢复行；`restoredGoal != null`（终态）→ 不打；`restoredGoal == null && goalTraces` → 原「已失效」。既有两处 javadoc 补一句新口径。
  - `CodeTuiView.switchToSession` 步骤 7 改传 `restoredGoalSnapshot()`；新增该私有方法。
  - `CodeTuiApplication:133` 改为 Interfaces 里写的两行。

- [ ] **Step 4: 跑测试确认绿**

  Run: 同 Step 2。Expected: PASS。再跑 `CodingAgentSwitchContextTest`、`CodeTuiViewSessionsPanelTest`、`ConversationStateTest`、`ConversationStateNotificationTest` 确认既有恢复/切换路径不受影响。

- [ ] **Step 5: Commit**

  ```bash
  git add springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/CodingAgent.java \
          springai-code-tui/src/main/java/io/github/javaside/springai/codetui/CodeTuiApplication.java \
          springai-code-tui/src/main/java/io/github/javaside/springai/codetui/ui/ConversationState.java \
          springai-code-tui/src/main/java/io/github/javaside/springai/codetui/ui/CodeTuiView.java \
          springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/CodingAgentGoalTest.java \
          springai-code-tui/src/test/java/io/github/javaside/springai/codetui/ui/HistoryReplayTest.java \
          springai-code-tui/src/test/java/io/github/javaside/springai/codetui/ui/GoalConcurrencyScenariosTest.java \
          springai-code-tui/src/test/java/io/github/javaside/springai/codetui/ui/CodeTuiViewSessionsPanelTest.java
  git commit -m "feat: 换会话/-c 恢复 goal 为 PAUSED(RESTORED)，回放提示行改为「未完成 goal，/goal-resume 继续」"
  ```

---
### Task 5: View 命令面（菜单 + 三条分支 + 取消体复用 + 裸 `/goal` 多行）

**Files:**
- Modify: `main/ui/CodeTuiView.java`：`COMMANDS`（`:404-429`）、`/goal` 分发（`:2687-2691`）、Esc 分支（`:2186-2215`）、`handleGoalCommand`（`:2825-2854`）、`printGoalPanel`（`:2865-2890`）、`goalNoticeIfTransitioned`（`:3012-3015`）
- Test: `test/ui/CodeTuiViewGoalCommandTest.java`（替换 `blankConditionRejectedWithNotice`，新增 7 例）
- Test: `test/ui/CodeTuiViewGoalSlotTest.java`（新增 3 例，用其既有 `GoalHandler`/`tickForTest` 装置）

**Interfaces:**
- Consumes: Task 1 `pauseByCommand()` / `resume()`，既有 `clear(via)`、Task 3 `restoreFrom`。
- Produces（全部 View 私有，无外部消费者）：
  - `private void cancelCurrentTurnForUser()` — 从 Esc 分支 `:2187-2212` 抽出的取消体（`userCancelledSinceLastTick` 置位、插话回填、`current.dispose()`、`state.cancelCurrent()`、`state.clearQueued()`、通用「已取消当前回合」notice）；Esc 分支改为 `cancelCurrentTurnForUser(); goalOnEsc(); return HANDLED;`
  - `private void clearGoal(String via)` — 从 `handleGoalCommand` 清除分支抽出（终态/INACTIVE 守卫 → `gm.clear(via)` → `pushInfo("◎ goal 已清除：…")`）
  - `private void goalPauseByCommand()` / `private void goalResumeByCommand()` / `private void printGoalUsage()` / `private static String pauseRefusalText(GoalManager gm)`

- [ ] **Step 1: 写失败测试 `CodeTuiViewGoalCommandTest`**

  删除 `blankConditionRejectedWithNotice`，用下面第一条替换；其余追加。装置沿用文件内 `GoalHandler` / `submit` / `drain` / `anyContains`；忙碌态照 `CodeTuiViewCancelNoticeTest:28` 用 `s.onTurnStarted(1)`。

  ```java
  @Test void bareGoalWhenInactivePrintsUsageBlockNotNotice(@TempDir Path root) {
      ConversationState s = new ConversationState(); GoalHandler h = new GoalHandler();
      CodeTuiView v = new CodeTuiView(s, h, root);
      submit(v, "/goal    ");
      assertEquals(GoalPhase.INACTIVE, h.gm.phase());
      assertEquals("", s.notice(), "用法走 scrollback，不再是一行 notice");
      List<String> lines = drain(s);
      for (String needle : List.of("/goal <条件>", "/goal-pause", "/goal-resume", "/goal-stop")) {
          assertTrue(anyContains(lines, needle), "用法块缺 " + needle + "：" + lines);
      }
  }

  @Test void pauseCancelsInFlightTurnEvenWhenUserTurn(@TempDir Path root) {
      ConversationState s = new ConversationState(); GoalHandler h = new GoalHandler();
      CodeTuiView v = new CodeTuiView(s, h, root);
      h.gm.activate("g");                       // goal RUNNING，在飞的是用户回合（模拟：用户刚发了一条消息）
      s.onTurnStarted(1);
      assertFalse(s.isIdle(), "前置：回合在飞");
      submit(v, "/goal-pause");
      assertTrue(s.isIdle(), "真停：在飞回合一并取消");
      assertEquals(GoalPhase.PAUSED, h.gm.phase());
      assertEquals(PauseReason.COMMAND, h.gm.snapshot().pauseReason());
      assertTrue(s.notice().contains("/goal-resume") && s.notice().contains("/goal-stop"), s.notice());
  }

  @Test void pauseOutsideRunningOnlyNoticesAndKeepsTurn(@TempDir Path root) {
      ConversationState s = new ConversationState(); GoalHandler h = new GoalHandler();
      CodeTuiView v = new CodeTuiView(s, h, root);
      s.onTurnStarted(1);
      submit(v, "/goal-pause");                 // INACTIVE：不动回合
      assertFalse(s.isIdle(), "非 RUNNING 不得取消在飞回合");
      assertTrue(s.notice().contains("尚未设定"), s.notice());
      h.gm.activate("g");
      h.gm.onVerdict(h.gm.currentEpoch(), new GoalVerdict(GoalVerdict.Outcome.SATISFIED, "全绿", false, null, "raw"));   // 终态（ui 包测试调不到包内 terminate）
      submit(v, "/goal-pause");
      assertTrue(s.notice().contains("已结束") && s.notice().contains("SATISFIED"), s.notice());
      h.gm.activate("g2"); h.gm.pauseByCommand();
      submit(v, "/goal-pause");
      assertTrue(s.notice().contains("已暂停") && s.notice().contains("COMMAND") && s.notice().contains("/goal-resume"), s.notice());
  }

  @Test void resumeNoticeByPhaseAndSuccess(@TempDir Path root) {
      ConversationState s = new ConversationState(); GoalHandler h = new GoalHandler();
      CodeTuiView v = new CodeTuiView(s, h, root);
      submit(v, "/goal-resume");
      assertTrue(s.notice().contains("尚未设定"), s.notice());
      h.gm.activate("g");
      submit(v, "/goal-resume");
      assertTrue(s.notice().contains("正在运行"), s.notice());
      h.gm.pauseByCommand();
      submit(v, "/goal-resume");
      assertEquals(GoalPhase.RUNNING, h.gm.phase());
      assertTrue(h.gm.hasAutoTurnPending(), "resume 立刻排自动轮");
      assertTrue(s.notice().contains("已恢复"), s.notice());
  }

  @Test void menuBareGoalFirstAndTabCompletesPause(@TempDir Path root) {
      ConversationState s = new ConversationState(); GoalHandler h = new GoalHandler();
      CodeTuiView v = new CodeTuiView(s, h, root);
      h.gm.activate("g");
      v.setInputForTest("/goal"); v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER));   // 菜单首个匹配须是裸 /goal
      assertEquals(GoalPhase.RUNNING, h.gm.phase(), "/goal 必须排在 /goal-pause 之前，否则回车误选暂停");
      List<String> lines = drain(s);
      assertTrue(anyContains(lines, "◎ goal：g") && anyContains(lines, "/goal-pause") && anyContains(lines, "/goal-stop"),
              "RUNNING 面板末尾列可用操作：" + lines);
      v.setInputForTest("/goal-p"); v.feedKeyForTest(KeyEvent.ofKey(KeyCode.TAB)); v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER));
      assertEquals(GoalPhase.PAUSED, h.gm.phase(), "Tab 补全出 /goal-pause 并执行");
      assertEquals(PauseReason.COMMAND, h.gm.snapshot().pauseReason());
  }

  @Test void pausedPanelListsResume(@TempDir Path root) {
      ConversationState s = new ConversationState(); GoalHandler h = new GoalHandler();
      CodeTuiView v = new CodeTuiView(s, h, root);
      h.gm.activate("g"); h.gm.pauseByCommand();
      submit(v, "/goal");
      List<String> lines = drain(s);
      assertTrue(anyContains(lines, "PAUSED(COMMAND)") && anyContains(lines, "/goal-resume") && anyContains(lines, "/goal-stop"), lines.toString());
  }

  @Test void stopCommandAndAliasesClear(@TempDir Path root) {
      ConversationState s = new ConversationState(); GoalHandler h = new GoalHandler();
      CodeTuiView v = new CodeTuiView(s, h, root);
      for (String cmd : List.of("/goal-stop", "/goal stop", "/goal clear")) {
          h.gm.activate("目标 " + cmd);
          submit(v, cmd);
          assertEquals(GoalPhase.CLEARED, h.gm.phase(), cmd);
          assertTrue(anyContains(drain(s), "已清除"), cmd);
      }
  }

  @Test void helpListsAllGoalCommands(@TempDir Path root) {
      ConversationState s = new ConversationState(); GoalHandler h = new GoalHandler();
      CodeTuiView v = new CodeTuiView(s, h, root);
      submit(v, "/help");
      List<String> lines = drain(s);
      assertEquals(4, lines.stream().filter(l -> l.strip().startsWith("/goal")).count(), lines.toString());
  }
  ```

  `CodeTuiViewGoalSlotTest` 追加（照文件内既有用例方式建 `GoalHandler h` / `CodeTuiView v`，`submit` 用 `setInputForTest` + Enter）：

  ```java
  @Test void resumeViaCommandDispatchesExactlyOnce(@TempDir Path root) {
      GoalHandler h = new GoalHandler();
      ConversationState s = new ConversationState();
      CodeTuiView v = new CodeTuiView(s, h, root);
      v.setInputForTest("/goal 目标"); v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER));
      v.tickForTest();                                        // 首轮自动轮
      assertEquals(1, h.submitted.size());
      v.tickForTest();                                        // 评估在飞（GatedEvaluator 阻塞在 gate）
      v.setInputForTest("/goal-pause"); v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER));
      assertEquals(GoalPhase.PAUSED, h.gm.phase());
      v.setInputForTest("/goal-resume"); v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER));
      assertEquals(GoalPhase.RUNNING, h.gm.phase());
      v.tickForTest();
      assertEquals(2, h.submitted.size(), "resume 后恰派一个自动轮");
      v.tickForTest();
      assertEquals(2, h.submitted.size(), "不得重复派发");
  }

  @Test void resumeWhileBusyWaitsForIdleThenDispatchesOnce(@TempDir Path root) {
      GoalHandler h = new GoalHandler();
      ConversationState s = new ConversationState();
      CodeTuiView v = new CodeTuiView(s, h, root);
      h.gm.activate("g");
      s.onTurnStarted(1);                                     // 在飞回合
      v.setInputForTest("/goal-pause"); v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER));
      assertTrue(s.isIdle(), "pause 取消在飞回合");
      s.onTurnStarted(1);                                     // 模拟取消尚未收尾（后台仍忙）
      v.setInputForTest("/goal-resume"); v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER));
      assertEquals(GoalPhase.RUNNING, h.gm.phase());
      assertTrue(h.gm.hasAutoTurnPending());
      v.tickForTest();                                        // busy：goal 槽不跑（UI 线程空闲批红线）
      assertEquals(0, h.submitted.size(), "忙碌时不得派发");
      s.onTurnComplete(1);                                    // 取消收尾完成 → IDLE
      v.tickForTest();
      assertEquals(1, h.submitted.size(), "空闲批派发恰一次");
      v.tickForTest();
      assertEquals(1, h.submitted.size(), "不得重复派发");
  }

  @Test void restoredPausePrintsNoTransitionLine(@TempDir Path root) {
      GoalHandler h = new GoalHandler();
      ConversationState s = new ConversationState();
      CodeTuiView v = new CodeTuiView(s, h, root);
      io.github.javaside.springai.codetui.agent.session.FileSessionRepository repo =
              new io.github.javaside.springai.codetui.agent.session.FileSessionRepository(root);
      repo.saveIfAbsent(Session.builder().id("s1").createdAt(Instant.now()).expiresAt(null).build());
      h.gm.bindSession(null, repo, () -> "s1");
      io.github.javaside.springai.codetui.agent.goal.GoalPersistentState snap =
              new io.github.javaside.springai.codetui.agent.goal.GoalPersistentState(
                      io.github.javaside.springai.codetui.agent.goal.GoalPersistentState.VERSION, "上次的目标",
                      GoalPhase.RUNNING, null, 2, 0, 0, 0, 0, "", "", "", Instant.now(), 0, List.of(), List.of());
      Session cur = repo.findById("s1");
      repo.save(Session.builder().id("s1").createdAt(cur.createdAt()).expiresAt(null)
              .metadata(Map.of(io.github.javaside.springai.codetui.agent.goal.GoalPersistentState.METADATA_KEY, snap.toJson())).build());
      assertTrue(h.gm.restoreFrom("s1"));                     // 等价 -c 恢复
      v.tickForTest();
      List<String> lines = new ArrayList<>();
      for (ConversationState.OutputLine ol; (ol = s.pollPending()) != null; ) lines.add(ol.text());   // 照 GoalCommandTest.drain
      assertTrue(lines.stream().noneMatch(l -> l.contains("◎ goal 已暂停")),
              "RESTORED 不走变迁总结行（提示行归 replayHistory），实际：" + lines);
      // 对照：命令暂停照常打总结行
      h.gm.resume(); h.gm.pauseByCommand();
      v.tickForTest();
      List<String> again = new ArrayList<>();
      for (ConversationState.OutputLine ol; (ol = s.pollPending()) != null; ) again.add(ol.text());
      assertTrue(again.stream().anyMatch(l -> l.contains("◎ goal 已暂停（COMMAND）")), "对照：COMMAND 暂停应有总结行：" + again);
  }
  ```

  `restoredPausePrintsNoTransitionLine` 的对照段依赖 `goalNoticeIfTransitioned` 的差分基线：RESTORED 那一拍已把基线推到 `PAUSED/RESTORED`，随后 `resume()`→RUNNING、`pauseByCommand()`→PAUSED/COMMAND，下一拍差分为真且 reason ≠ RESTORED → 打总结行。

- [ ] **Step 2: 跑测试确认红**

  Run: `mvn -pl springai-code-tui -am test -Dtest='CodeTuiViewGoalCommandTest,CodeTuiViewGoalSlotTest' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: `bareGoalWhenInactivePrintsUsageBlockNotNotice`（notice 非空）、`pauseCancelsInFlightTurnEvenWhenUserTurn`（命令未知、被当普通消息）、`menuBareGoalFirstAndTabCompletesPause`、`helpListsAllGoalCommands`（3 条变 4 条）等红。

- [ ] **Step 3: 实现**

  - `COMMANDS`：在 `/goal` 行之后、`/continue` 之前插入三条（顺序硬约束）：
    ```java
    new SlashCommand("/goal",     "目标循环：/goal <条件> 设定 · 裸 /goal 查看状态"),
    new SlashCommand("/goal-pause",  "暂停目标循环（等同 Esc 一次；/goal-resume 恢复）"),
    new SlashCommand("/goal-resume", "从暂停处恢复目标循环（含重启后恢复的会话）"),
    new SlashCommand("/goal-stop",   "停止并清除目标循环"),
    ```
  - 分发：在既有 `/goal` 分支之前加
    ```java
    if (cmd.equals("/goal-pause"))  { clearInput(); goalPauseByCommand(); return; }
    if (cmd.equals("/goal-resume")) { clearInput(); goalResumeByCommand(); return; }
    if (cmd.equals("/goal-stop"))   { clearInput(); clearGoal("goal-stop"); return; }
    ```
  - Esc 分支：`:2187-2212` 整段抽进 `cancelCurrentTurnForUser()`（原注释一并搬走），Esc 分支剩 `cancelCurrentTurnForUser(); goalOnEsc(); return EventResult.HANDLED;`。`cancelTurnFor`（模态路径）**不动**。
  - `handleGoalCommand`：清除分支抽成 `clearGoal(via)`；`printGoalPanel` 的 INACTIVE 分支改为 `printGoalUsage()`（`pushInfo` 六行，文案照 spec §3.2）；面板末尾按相位追加一行「可用：…」。
  - `goalPauseByCommand()`：`goal()==null` → notice「goal 未启用」；`phase()!=RUNNING` → `setNotice(pauseRefusalText(gm))` **且不碰回合**；否则 `cancelCurrentTurnForUser(); gm.pauseByCommand(); setNotice("◎ goal 已暂停，/goal-resume 继续 · /goal-stop 放弃")`。
  - `pauseRefusalText`：INACTIVE → `尚未设定 goal：/goal <条件> 设定`；PAUSED → `goal 已暂停（<reason>），/goal-resume 恢复`；终态 → `goal 已结束（<phase>），/goal <条件> 设定新目标`。
  - `goalResumeByCommand()`：INACTIVE → `尚未设定 goal：/goal <条件> 设定`；终态 → `goal 已结束（<phase>），/goal <条件> 设定新目标`；RUNNING → `goal 正在运行`；PAUSED → `gm.resume(); setNotice("◎ goal 已恢复，下一轮自动继续")`。javadoc：不调 `goalUserDispatch()`（它会清 pending）。
  - `goalNoticeIfTransitioned`：PAUSED 分支加 `&& reason != PauseReason.RESTORED`，注释引 spec §3.5（恢复提示行归 `replayHistory`，避免双份）。

- [ ] **Step 4: 跑测试确认绿**

  Run: 同 Step 2。Expected: PASS。再跑 `CodeTuiViewCancelNoticeTest`、`GoalConcurrencyScenariosTest`、`GoalIntegrationScenariosTest`、`CodeTuiViewClearTest` 确认 Esc/取消/清理既有行为不变。

- [ ] **Step 5: Commit**

  ```bash
  git add springai-code-tui/src/main/java/io/github/javaside/springai/codetui/ui/CodeTuiView.java \
          springai-code-tui/src/test/java/io/github/javaside/springai/codetui/ui/CodeTuiViewGoalCommandTest.java \
          springai-code-tui/src/test/java/io/github/javaside/springai/codetui/ui/CodeTuiViewGoalSlotTest.java
  git commit -m "feat: /goal-pause /goal-resume /goal-stop 命令（补全菜单可发现、真停复用 Esc 取消路径、裸 /goal 多行用法）"
  ```

---

### Task 6: 文档同步 + 全量回归 + 合并

**Files:**
- Modify: `springai-code-tui/docs/guide/reference.md:68-70`
- Modify: `springai-code-tui/docs/implementation-map.md`（goal 条目）
- Modify: `springai-code-tui/README.md`（goal 段落，若有）
- Modify: `docs/superpowers/specs/2026-09-23-code-tui-goal-design.md:3-6`（头部加一行「口径变更」指向新 spec）
- Modify: `docs/superpowers/specs/2026-11-28-code-tui-goal-pause-resume-design.md:4`（状态 → 已实现）

- [ ] **Step 1: 文档**

  `reference.md` 命令表把三行 `/goal*` 换成：

  ```markdown
  | `/goal <条件>` | 设定目标循环：agent 跨轮自主推进，每轮结束由独立小模型评估是否达成，未达成则带着结论继续；配轮数 / 无进展 / token 预算三重熔断（均为暂停语义，`/goal-resume` 或发消息恢复）。评估器与各阈值由 `CODETUI_GOAL_*` 环境变量配置（清单见 `bin/config.env.example`） |
  | `/goal` | 目标状态面板：条件、状态（RUNNING/PAUSED(原因)/终态）、轮次 N/M、token 用量、stalled 连击、最近 8 条评估轨迹与运行时长，末行列当前可用操作；未设定时打用法清单；终态后报告保留至下一个 `/goal` 命令 |
  | `/goal-pause` | 真暂停：取消在飞回合，goal → `PAUSED(COMMAND)`；等同 Esc 一次（Esc 对此暂停态不再升级为取消，放弃用 `/goal-stop`） |
  | `/goal-resume` | 从暂停处恢复：回 RUNNING 并立刻派发一个带目标/上轮结论/进度账本的自动轮；熔断暂停同样可恢复（计数清零） |
  | `/goal-stop`（别名 `/goal stop`、`/goal clear`） | 停止并清除目标，回显被清条件 |
  ```

  同节末尾加一段：**跨会话**——goal 快照落在会话文件（`Session.metadata["codetui.goal"]`，JSON），`-c` / `/resume` / `/fork` 恢复出未完成的 goal 时一律为 `PAUSED(RESTORED)`，回放头部提示一行，`/goal-resume` 接着跑、`/goal-stop` 放弃；此态下发普通消息**不**算恢复。首轮结束前进程被杀的 goal 无快照，仍提示「已失效」。

  `implementation-map.md`：定位 `/goal` 条目，补三行（命令面三条命令 → `CodeTuiView` 分支；落盘/恢复 → `GoalManager.persistIfBound/restoreFrom` + `GoalPersistentState`；换会话接线 → `CodingAgent.switchContext`）。
  `README.md`：`grep -n "/goal" README.md`，在既有 goal 句后补「`/goal-pause` / `/goal-resume` / `/goal-stop`，goal 随会话落盘、`-c` 可续」。
  旧 spec 头部 `- 参考：` 之前插一行：`- 口径变更：2026-11-28 起持久化与 pause/resume 由 [2026-11-28-code-tui-goal-pause-resume-design.md](2026-11-28-code-tui-goal-pause-resume-design.md) 取代（§1 持久化行、§2「不做 pause/resume」）`。
  新 spec 状态行改 `- 状态：已批准·已实现（计划：docs/superpowers/plans/2026-11-28-code-tui-goal-pause-resume.md）`。

- [ ] **Step 2: 全量回归**

  Run: `mvn -pl springai-code-tui -am test`
  Expected: BUILD SUCCESS，Tests run 无 Failures/Errors（已知 flaky `CodingAgentSpikeTest.todoTurnIdBinding` 需 key 门控，默认跳过）。
  Run: `mvn -DskipTests package`（对齐 CI 编译其余模块）。Expected: BUILD SUCCESS。

- [ ] **Step 3: Commit**

  ```bash
  git add springai-code-tui/docs/guide/reference.md springai-code-tui/docs/implementation-map.md springai-code-tui/README.md \
          docs/superpowers/specs/2026-09-23-code-tui-goal-design.md docs/superpowers/specs/2026-11-28-code-tui-goal-pause-resume-design.md
  git commit -m "docs: reference/implementation-map/README 同步 /goal 暂停·恢复·跨会话持久化，新旧 spec 状态回填"
  ```

- [ ] **Step 4: 确认工作树干净并合并**

  ```bash
  git status --short            # 期望空
  git checkout main && git merge --no-ff feature/goal-pause-resume -m "merge: feature/goal-pause-resume —— /goal 暂停·恢复·跨会话持久化（命令面 + Session metadata 落盘 + -c 续跑）"
  mvn -pl springai-code-tui -am test   # 合并后复跑一次
  ```

---

## 变异测试清单（分散在各 Task，汇总备查）

| 改坏什么 | 应变红的测试 |
|---|---|
| `pauseByEsc` 第二级去掉 `pauseReason == ESC` | Task 1 `escDoesNotUpgradeCommandOrRestoredPause` |
| `persistIfBound` 去掉 `synchronized (persistLock)` | Task 2 `staleWriteCannotOverwriteNewerSnapshot` |
| `persistIfBound` 去掉 `if (phase == INACTIVE) return` | Task 2 `inactiveNeverPersistsOrDeletesKey` |
| `restoreFrom` 不换代（删 `epoch = goalIds.incrementAndGet()`） | Task 3 `restoreBumpsEpochSoLateVerdictIsDropped` |
| `switchContext` 把 `restoreFrom` 挪到换 id 之前 | Task 4 `switchContextRestoresGoalFromTargetSession`（写回落旧会话 / 读不到） |
| `COMMANDS` 把 `/goal-pause` 挪到 `/goal` 之前 | Task 5 `menuBareGoalFirstAndTabCompletesPause` |

每次改坏→红→改回→绿，最后 `git status --short` 为空。


