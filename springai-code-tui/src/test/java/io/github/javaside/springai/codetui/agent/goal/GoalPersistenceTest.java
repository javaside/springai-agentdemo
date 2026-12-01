package io.github.javaside.springai.codetui.agent.goal;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.javaside.springai.codetui.agent.session.FileSessionRepository;
import io.github.javaside.springai.codetui.agent.session.HistoryRewritingRepository;
import io.github.javaside.springai.codetui.agent.session.TokenUsageAccumulator;
import org.springframework.ai.chat.messages.UserMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventQuery;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;

import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/** goal 快照 ⇄ Session metadata 的落盘行为（spec §4.3 / §5.3）：真仓库、真线程交错。 */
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

    /** 模拟「重启后的新进程」：全新 GoalManager（无内存状态），只绑到同一个仓库的同一个会话。 */
    GoalManager freshBound(String sid) {
        GoalManager g = new GoalManager(cfg(), null);
        g.bindSession(null, repo, () -> sid);
        return g;
    }

    /** 绕过 GoalManager 直接往会话 metadata 塞快照原文（坏 JSON / 未知版本 / 手工构造的 tokenSpent）。 */
    void putRaw(String sid, String json) {
        Session cur = repo.findById(sid);
        Map<String, Object> meta = new HashMap<>(cur.metadata() == null ? Map.of() : cur.metadata());
        meta.put(GoalPersistentState.METADATA_KEY, json);
        repo.save(Session.builder().id(sid).createdAt(cur.createdAt()).expiresAt(cur.expiresAt())
                .metadata(Map.copyOf(meta)).build());
    }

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
        gm.activate("旧 goal");
        // 先攒出非零的轮次/记录/轨迹/结论，否则下面「reset 清零」的断言只是在对初值自说自话
        // （turnsUsed 本来就是 0、history 本来就是空），把 reset() 里的清零代码删了照样绿。
        gm.takeAutoTurn();
        gm.recordTurnMaterial(new GoalTurnMaterial("做了 A", 2, null));
        gm.beginEvaluation();
        gm.onVerdict(gm.currentEpoch(), unsat("还差 B", "✓ A ✗ B"));
        assertEquals(1, gm.snapshot().turnsUsed(), "前置：轮次须为 1");
        gm.pauseByCommand();
        GoalPersistentState before = stored("s1");
        assertNotNull(before);
        assertEquals(1, before.turnsUsed(), "前置：落盘快照须带着非零轮次，否则「不覆盖」断言是空的");
        assertEquals(1, before.history().size());
        gm.reset();
        gm.persistIfBound();                                   // 模拟 switchContext 窗口里的迟到落盘
        assertEquals(before, stored("s1"), "INACTIVE 不得写、不得删键");
        // carry-in：reset() 须把其余 goal 字段一并清零——INACTIVE 不该残留旧 goal 的轮次/记录，
        // 否则「无 goal」时 captureLocked()/snapshot() 会吐出旧 goal 的残影
        synchronized (gm) { var s = gm.captureLocked();
            assertEquals(0, s.turnsUsed()); assertTrue(s.history().isEmpty());
            assertTrue(s.evalTraces().isEmpty()); assertNull(s.lastEvalReason()); }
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
        try {
            awaitUntil(() -> g.snapshot().turnsUsed() == 2);   // B 已改状态（尚未写盘）
            // 存活性断言是杀「无 persistLock」变异的确定性一击：正确实现下 A 持着 persistLock 卡在 save，
            // B 改完状态必然卡在 persistLock 上；没有 persistLock 时 B 畅通无阻、500ms 内写完退出——这里就红，
            // 不必去赌 A/B 两次 save 谁后落盘（awaitUntil 首检若落在 B 写盘之后，那场赌局是变异赢）。
            b.join(500);
            assertTrue(b.isAlive(), "B 须在 persistLock 上排队（不得抢在 A 之前写盘）");
        } finally {
            release.countDown();                               // 断言失败也放 A 走，不留悬挂线程
        }
        a.join(5_000); b.join(5_000);
        assertFalse(a.isAlive(), "A 须在 5s 内结束"); assertFalse(b.isAlive(), "B 须在 5s 内结束");
        assertEquals(2, stored("s1").turnsUsed(), "旧快照不得覆盖新状态（A 的 turnsUsed=1 若后写即红）");
    }

    @Test void fromJsonRejectsBadJson() {
        assertNull(GoalPersistentState.fromJson("{not json"));
        assertNull(GoalPersistentState.fromJson("null"));
    }

    // ── restoreFrom：读快照 → 非终态落 PAUSED(RESTORED)、终态原样、token 结转（spec §3.5 / §5.4） ──────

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

    /**
     * 补充（简报之外）：accumulator 在换会话时会被 CodingAgent.switchContext 整体归零——若基线取在归零之前，
     * 恢复后 Δ 为负；结转不能被这个负 Δ 吃掉（只钳 Δ、不钳和）。Task 4 接线时基线仍应取在归零之后，这里是兜底。
     */
    @Test void carriedSpentSurvivesAccumulatorReset() {
        ensureSession("s1");
        putRaw("s1", new GoalPersistentState(1, "g", GoalPhase.RUNNING, null, 0, 0, 0, 0, 0,
                "", "", "", Instant.now(), 900, List.of(), List.of()).toJson());
        TokenUsageAccumulator usage = new TokenUsageAccumulator();
        usage.record(new org.springframework.ai.chat.metadata.DefaultUsage(200, 0, 200, null, 0L, 0L));
        GoalManager g = new GoalManager(new GoalConfig(25, 3, 1_000L, 0, 2, 2, 3, 60, ""), usage);
        g.bindSession(null, repo, () -> "s1");
        assertTrue(g.restoreFrom("s1"));                      // 基线=200
        usage.reset();                                        // 基线作废：Δ = -200
        assertEquals(900, g.snapshot().tokenSpent(), "负增量不得吃掉结转");
        usage.record(new org.springframework.ai.chat.metadata.DefaultUsage(100, 0, 100, null, 0L, 0L));
        assertEquals(900, g.snapshot().tokenSpent(), "accumulator 归零后的 100 仍低于旧基线：Δ 继续按 0 计");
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

    /**
     * 补充（简报之外）：上面那条里 reset() 自己也换代，删掉 restoreFrom 的换代照样绿——杀不掉变异。
     * 这里不先 reset、直接在一个已有 goal 的实例上恢复：换代必须是 restoreFrom 自己做的。
     */
    @Test void restoreBumpsEpochOnItsOwn() {
        ensureSession("s1"); gm.activate("g"); gm.pauseByCommand();
        GoalManager g = freshBound("s1");
        g.activate("本进程里的 goal");                         // 违反「先 reset」契约的调用顺序
        long e = g.currentEpoch();
        assertTrue(g.restoreFrom("s1"));
        assertTrue(g.currentEpoch() > e, "restoreFrom 自身换代，不依赖调用方先 reset()");
        g.onVerdict(e, new GoalVerdict(GoalVerdict.Outcome.SATISFIED, "迟到", false, null, "raw"));
        assertEquals(GoalPhase.PAUSED, g.phase());
        assertEquals(PauseReason.RESTORED, g.snapshot().pauseReason());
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

    /** 补充（简报之外）：读仓库抛异常与落盘失败同纪律——warn 不抛、状态不动、返回 false（-c 启动路径不能因此崩）。 */
    @Test void repositoryReadFailureWarnsAndStaysInactive() {
        GoalManager g = new GoalManager(cfg(), null);
        g.bindSession(null, new ForwardingRepo(repo, s -> { }, id -> { throw new RuntimeException("boom"); }), () -> "s1");
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(GoalManager.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>(); appender.start(); logger.addAppender(appender);
        try {
            assertFalse(g.restoreFrom("s1"));
            assertEquals(GoalPhase.INACTIVE, g.phase());
            assertEquals(1, warns(appender), "恰一行 WARN:" + appender.list);
            assertTrue(appender.list.get(0).getFormattedMessage().contains("读取失败"), appender.list.toString());
        } finally { logger.detachAppender(appender); }
    }

    // ── 测试助手 ──────────────────────────────────────────────────────

    /** {@code latch.await(5s)} 吞 {@link InterruptedException}（钩子里没法抛受检异常）。 */
    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /** ≤5s 轮询 10ms。 */
    private static void awaitUntil(BooleanSupplier cond) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!cond.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("awaitUntil 超时（5s）");
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("awaitUntil 被中断");
            }
        }
    }

    /** appender 捕到的 WARN 行数（恢复路径的坏快照只许 WARN、不许 ERROR/堆栈）。 */
    private static long warns(ListAppender<ILoggingEvent> appender) {
        return appender.list.stream().filter(e -> e.getLevel() == Level.WARN).count();
    }

    /**
     * 全部方法转发给构造传入的 {@link FileSessionRepository}，唯 {@code save(Session)} 先调
     * {@code hook} 再转发——用来在落盘路径上制造确定性的交错/故障。
     * {@code findById} 可选经 {@code lookup} 覆盖（{@code null}=转发）——用来在<b>读</b>路径上制造故障
     * （{@code FileSessionRepository} 是 final，不能匿名继承）。
     */
    static final class ForwardingRepo implements HistoryRewritingRepository {
        private final FileSessionRepository delegate;
        private final Consumer<Session> hook;
        private final Function<String, Session> lookup;

        ForwardingRepo(FileSessionRepository delegate, Consumer<Session> hook) {
            this(delegate, hook, null);
        }

        ForwardingRepo(FileSessionRepository delegate, Consumer<Session> hook, Function<String, Session> lookup) {
            this.delegate = delegate;
            this.hook = hook;
            this.lookup = lookup;
        }

        @Override public Session save(Session session) { hook.accept(session); return delegate.save(session); }
        @Override public boolean saveIfAbsent(Session session) { return delegate.saveIfAbsent(session); }
        @Override public Session findById(String sessionId) { return lookup == null ? delegate.findById(sessionId) : lookup.apply(sessionId); }
        @Override public List<Session> findByMetadata(String name, String value) { return delegate.findByMetadata(name, value); }
        @Override public void delete(String sessionId) { delegate.delete(sessionId); }
        @Override public int deleteExpiredSessions(Instant before) { return delegate.deleteExpiredSessions(before); }
        @Override public void appendEvent(SessionEvent event) { delegate.appendEvent(event); }
        @Override public boolean appendEvents(String sessionId, List<SessionEvent> events, long expectedVersion) { return delegate.appendEvents(sessionId, events, expectedVersion); }
        @Override public long getEventVersion(String sessionId) { return delegate.getEventVersion(sessionId); }
        @Override public List<SessionEvent> findEvents(String sessionId, EventFilter filter) { return delegate.findEvents(sessionId, filter); }
        @Override public List<SessionEvent> searchEvents(String sessionId, EventQuery query) { return delegate.searchEvents(sessionId, query); }
        @Override public void replaceEvents(String sessionId, List<SessionEvent> events) { delegate.replaceEvents(sessionId, events); }
        @Override public boolean replaceEvents(String sessionId, List<SessionEvent> events, long expectedVersion) { return delegate.replaceEvents(sessionId, events, expectedVersion); }
    }
}
