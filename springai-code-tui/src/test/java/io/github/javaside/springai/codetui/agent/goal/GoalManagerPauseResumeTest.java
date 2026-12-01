package io.github.javaside.springai.codetui.agent.goal;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** /goal-pause · /goal-resume · reset 的纯状态机行为（spec §3.3 / §3.4 / §5.1 / §5.2）。 */
class GoalManagerPauseResumeTest {

    private static GoalConfig cfg() {
        return new GoalConfig(25, 3, 5_000_000L, 0, 2, 2, 3, 60, "");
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
}
