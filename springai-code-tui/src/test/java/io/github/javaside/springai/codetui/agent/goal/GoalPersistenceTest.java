package io.github.javaside.springai.codetui.agent.goal;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.javaside.springai.codetui.agent.session.FileSessionRepository;
import io.github.javaside.springai.codetui.agent.session.HistoryRewritingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventQuery;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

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

    /**
     * 全部方法转发给构造传入的 {@link FileSessionRepository}，唯 {@code save(Session)} 先调
     * {@code hook} 再转发——用来在落盘路径上制造确定性的交错/故障。
     */
    static final class ForwardingRepo implements HistoryRewritingRepository {
        private final FileSessionRepository delegate;
        private final Consumer<Session> hook;

        ForwardingRepo(FileSessionRepository delegate, Consumer<Session> hook) {
            this.delegate = delegate;
            this.hook = hook;
        }

        @Override public Session save(Session session) { hook.accept(session); return delegate.save(session); }
        @Override public boolean saveIfAbsent(Session session) { return delegate.saveIfAbsent(session); }
        @Override public Session findById(String sessionId) { return delegate.findById(sessionId); }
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
