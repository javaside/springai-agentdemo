package io.github.javaside.springai.codetui.agent.goal;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** /goal-pause · /goal-resume · reset 的纯状态机行为（spec §3.3 / §3.4 / §5.1 / §5.2）。 */
class GoalManagerPauseResumeTest {

    private static GoalConfig cfg() {
        return new GoalConfig(25, 3, 5_000_000L, 0, 2, 2, 3, 60, "");
    }

    /** UNSATISFIED + stalled（无滚动记录 = 无机器信号，只按 verdict 计）：onVerdict 放行后 stalledStreak+1。 */
    private static GoalVerdict stalledVerdict() {
        return new GoalVerdict(GoalVerdict.Outcome.UNSATISFIED, "r", true, null, "raw");
    }

    /**
     * 制造一次真实停滞（照 resumedTurnUsesAutoPromptAndCounts 的 takeAutoTurn → beginEvaluation → onVerdict）：
     * stalledStreak=1 &lt; stalledLimit=3，不触发熔断。不先发轮 beginEvaluation 会因 pending 返回 -1。
     * 末尾断言计数为 1 是前置条件——否则后面「resume 后归零」永远是 0==0，把清零代码删了也绿。
     */
    private static void seedOneStall(GoalManager gm) {
        gm.takeAutoTurn();
        long e = gm.beginEvaluation();
        assertNotEquals(-1L, e, "评估应可发起");
        gm.onVerdict(e, stalledVerdict());
        assertEquals(1, gm.snapshot().stalledStreak(), "前置：停滞计数须为 1，否则归零断言是空的");
    }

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
            gm.activate("g");
            seedOneStall(gm);                                   // 计数先非零，下面的归零断言才有意义
            gm.pause(r);
            long v = gm.uiVersion();
            gm.resume();
            assertEquals(GoalPhase.RUNNING, gm.phase(), r.name());
            assertNull(gm.snapshot().pauseReason());
            assertEquals(0, gm.snapshot().stalledStreak(), r.name() + " → resume 必须清零停滞计数");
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

    // ── 四族熔断计数清零（snapshot() 只投影 stalledStreak，其余三族用「熔断预算」反证） ──────
    //
    // 反证口径：先让某族计数 = 1（低于阈值），pause → resume 之后再凑到「若未清零恰好熔断」的次数，
    // 断言仍 RUNNING；末尾再补一次让清零后的计数恰好达阈值、断言熔断——证明这一族一直在计数，
    // 前一个 RUNNING 不是因为回调没记账（否则删掉 resume() 的清零代码这些用例照样绿）。

    /** errorRetry=2：连续第 3 次普通错误才 PAUSED(ERROR)。 */
    @Test void resumeClearsErrorStreak() {
        GoalManager gm = new GoalManager(cfg(), null);
        gm.activate("g");
        gm.onTurnError(new RuntimeException("x"));            // errorStreak=1
        gm.pauseByCommand();
        gm.resume();
        gm.onTurnError(new RuntimeException("y"));
        gm.onTurnError(new RuntimeException("z"));            // 未清零则 1+2=3 > 2 → PAUSED(ERROR)
        assertEquals(GoalPhase.RUNNING, gm.phase(), "resume 后错误连击须从头计");
        gm.onTurnError(new RuntimeException("w"));            // 清零后的第 3 连击 → 熔断
        assertEquals(GoalPhase.PAUSED, gm.phase());
        assertEquals(PauseReason.ERROR, gm.snapshot().pauseReason());
    }

    /** evalFailLimit=2。resume 置了 pending，须先消费自动轮才能 beginEvaluation。 */
    @Test void resumeClearsEvalFailures() {
        GoalManager gm = new GoalManager(cfg(), null);
        gm.activate("g");
        gm.takeAutoTurn();
        long e1 = gm.beginEvaluation();
        assertNotEquals(-1L, e1, "评估应可发起");
        gm.onEvaluationFailure(e1, new RuntimeException("timeout"));   // evalFailures=1
        gm.pauseByCommand();
        gm.resume();
        gm.takeAutoTurn();                                    // 消费 resume 排的自动轮（否则 beginEvaluation 返回 -1）
        long e2 = gm.beginEvaluation();
        assertNotEquals(-1L, e2, "评估应可发起");
        gm.onEvaluationFailure(e2, new RuntimeException("timeout again"));   // 未清零则 1+1 ≥ 2 → PAUSED(EVALUATOR)
        assertEquals(GoalPhase.RUNNING, gm.phase(), "resume 后评估失败计数须从头计");
        long e3 = gm.beginEvaluation();                       // 回调即终点：在飞已自清，可直接重评
        assertNotEquals(-1L, e3, "评估应可发起");
        gm.onEvaluationFailure(e3, new RuntimeException("timeout 3"));       // 清零后的第 2 次 → 熔断
        assertEquals(GoalPhase.PAUSED, gm.phase());
        assertEquals(PauseReason.EVALUATOR, gm.snapshot().pauseReason());
    }

    /**
     * onProtocolFailure 同时给 stalledStreak 记账（spec §7），默认配置两族同阈值 3 且 STALLED 优先，分不清是谁熔断。
     * 这里 stalledLimit 抬到 5、protocolFailLimit 压到 2，让协议族单独触发。
     */
    @Test void resumeClearsProtocolFailures() {
        GoalManager gm = new GoalManager(new GoalConfig(25, 5, 5_000_000L, 0, 2, 2, 2, 60, ""), null);
        gm.activate("g");
        gm.takeAutoTurn();
        long e1 = gm.beginEvaluation();
        assertNotEquals(-1L, e1, "评估应可发起");
        gm.onProtocolFailure(e1, "no verdict line");          // protocolFailures=1、stalledStreak=1（均不熔断）
        assertEquals(1, gm.snapshot().stalledStreak());
        gm.pauseByCommand();
        gm.resume();
        assertEquals(0, gm.snapshot().stalledStreak(), "协议失败记入的停滞账同样清零");
        gm.takeAutoTurn();                                    // 消费 resume 排的自动轮
        long e2 = gm.beginEvaluation();
        assertNotEquals(-1L, e2, "评估应可发起");
        gm.onProtocolFailure(e2, "still no verdict");         // 未清零则 1+1 ≥ 2 → PAUSED(PROTOCOL)
        assertEquals(GoalPhase.RUNNING, gm.phase(), "resume 后协议失败计数须从头计");
        long e3 = gm.beginEvaluation();                       // 协议失败不派发新轮：无 pending 阻塞，可直接重评
        assertNotEquals(-1L, e3, "评估应可发起");
        gm.onProtocolFailure(e3, "garbage again");            // 清零后的第 2 次 → 熔断（此时 stalledStreak=2 < 5，不是 STALLED）
        assertEquals(GoalPhase.PAUSED, gm.phase());
        assertEquals(PauseReason.PROTOCOL, gm.snapshot().pauseReason());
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
        gm.activate("g");
        seedOneStall(gm);                                      // 计数非零：RESTORED 上的普通消息不得清它
        gm.pause(PauseReason.RESTORED);
        long v = gm.uiVersion();
        gm.onUserDispatch();
        assertEquals(GoalPhase.PAUSED, gm.phase(), "RESTORED 只认 /goal-resume");
        assertEquals(PauseReason.RESTORED, gm.snapshot().pauseReason());
        assertFalse(gm.hasAutoTurnPending());
        assertEquals(1, gm.snapshot().stalledStreak(), "RESTORED 上普通消息不清熔断计数");
        assertEquals(v, gm.uiVersion(), "RESTORED 上普通消息除 dispatchSerial 外零变更：不推版本");
        gm.resume();
        assertEquals(GoalPhase.RUNNING, gm.phase());
        assertEquals(0, gm.snapshot().stalledStreak(), "只认 /goal-resume：恢复才清计数");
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

    /**
     * reset() 的 INFO 只在「原本有 goal」时打：Task 2/4 会在每次换会话时调用它，无 goal 的会话是常态，
     * 无条件输出会让日志里每次换会话都多一行「旧会话快照保留」——而此时根本没有快照可保留。
     * 状态/返回值杀不掉这条变异（INACTIVE 上 reset 的状态变化两种写法一模一样），只能断言日志本身
     * （照 ModelPreferenceTest.missingFileLogsNothing 先例挂 ListAppender）。
     */
    @Test void resetLogsOnlyWhenGoalWasActive() {
        Logger logger = (Logger) LoggerFactory.getLogger(GoalManager.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            GoalManager gm = new GoalManager(cfg(), null);
            gm.reset();                                       // INACTIVE：没有 goal 可保留，一个字都不该打
            assertEquals(List.of(), resetLogs(appender), "无 goal 的会话 reset 不刷「已重置」");
            gm.activate("g");
            gm.reset();
            assertEquals(1, resetLogs(appender).size(), "有 goal 时换会话重置须留一行审计:" + appender.list);
            assertTrue(resetLogs(appender).get(0).contains("已重置"));
            gm.reset();                                       // 已 INACTIVE 再 reset：同样静默
            assertEquals(1, resetLogs(appender).size(), "INACTIVE 上重复 reset 不应再刷日志");
        } finally {
            logger.detachAppender(appender);
        }
    }

    private static List<String> resetLogs(ListAppender<ILoggingEvent> appender) {
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage)
                .filter(m -> m.contains("已重置")).toList();
    }

    /**
     * 终审 Minor #4：已 INACTIVE 时 {@code reset()} 是 no-op——不推 {@code uiVersion}、不 publish。修前每次
     * {@code /clear}、{@code /resume} 到无 goal 的会话都白推一版、白唤醒一次 UI（落盘虽被 INACTIVE 门挡住），
     * 与本类「no-op 不推版本」口径（pauseByCommand / resume / onUserDispatch 同款断言）不一致。
     * 状态/返回值杀不掉这条变异（INACTIVE 上 reset 前后状态相同），只能钉版本号与 listener 调用次数。
     * 对照：真有 goal 时 reset 照常推版本并通知（行为不变）。
     */
    @Test void resetOnInactiveIsNoOpWithoutVersionBumpOrPublish() {
        GoalManager gm = new GoalManager(cfg(), null);
        java.util.concurrent.atomic.AtomicInteger notified = new java.util.concurrent.atomic.AtomicInteger();
        gm.setUiChangeListener(bits -> notified.incrementAndGet());
        long v = gm.uiVersion();
        gm.reset();                                           // INACTIVE：没有 goal 可重置
        assertEquals(v, gm.uiVersion(), "INACTIVE 上 reset 不推版本");
        assertEquals(0, notified.get(), "INACTIVE 上 reset 不 publish");
        gm.reset();                                           // 重复：同样静默
        assertEquals(v, gm.uiVersion(), "INACTIVE 上重复 reset 仍不推版本");

        gm.activate("g");                                     // 对照：有 goal 时行为不变
        long v2 = gm.uiVersion();
        int n2 = notified.get();
        gm.reset();
        assertEquals(GoalPhase.INACTIVE, gm.phase());
        assertTrue(gm.uiVersion() > v2, "有 goal 时 reset 推版本");
        assertTrue(notified.get() > n2, "有 goal 时 reset 通知 UI");
    }
}
