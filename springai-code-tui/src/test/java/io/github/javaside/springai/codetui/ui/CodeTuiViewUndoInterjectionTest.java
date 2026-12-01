package io.github.javaside.springai.codetui.ui;

import dev.tamboui.tui.event.KeyCode;
import dev.tamboui.tui.event.KeyEvent;
import dev.tamboui.tui.event.KeyModifiers;
import io.github.javaside.springai.codetui.agent.seam.SubmitHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.Disposable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ctrl+Z 撤回最后一条未送达的插话 / 排队消息：放回输入框（追加不覆盖）、不碰回合。
 *
 * <p>与 Esc 的分工一句话：Esc 是「都别跑了」（取消整个回合），Ctrl+Z 是「刚才那句不算」。
 * Esc 路径的回归在 {@link CodeTuiViewInterjectionCancelTest}，本类只钉 Ctrl+Z 这条新线。
 */
class CodeTuiViewUndoInterjectionTest {

    /**
     * 插话队列替身。<b>必须真的消费</b>：{@code takeBackLastInterjection} 若退化成只读不删，
     * 「面板接错」类变异只会表现成面板没变，测不出撤回是否真的从队列里拿走了东西。
     */
    private static final class Handler implements SubmitHandler {
        final List<String> pending = new ArrayList<>();
        @Override public Disposable submit(String text) { return () -> {}; }
        @Override public void interject(String text) { pending.add(text); }
        @Override public int pendingInterjections() { return pending.size(); }
        @Override public List<String> pendingInterjectionTexts() { return List.copyOf(pending); }
        @Override public Optional<String> takeBackLastInterjection() {
            return pending.isEmpty() ? Optional.empty() : Optional.of(pending.remove(pending.size() - 1));
        }
    }

    private static KeyEvent ctrlZ() {
        return KeyEvent.ofChar('z', KeyModifiers.CTRL);   // KeyEvent 无 withCtrl()；javap 核实：ofChar(char, KeyModifiers)
    }

    private static CodeTuiView busyView(ConversationState s, Handler h) {
        CodeTuiView v = new CodeTuiView(s, h, Path.of("."));
        s.onTurnStarted(1);
        return v;
    }

    @Test void undoTakesNewestInterjectionIntoInput(@TempDir Path root) {
        ConversationState s = new ConversationState(); Handler h = new Handler();
        CodeTuiView v = busyView(s, h);
        h.interject("第一句"); h.interject("第二句");
        v.feedKeyForTest(ctrlZ());
        assertEquals("第二句", v.inputTextForTest(), "最后一条进输入框");
        assertEquals(List.of("第一句"), h.pending, "其余保序");
        // 简报原文是 assertFalse(contains("第二句"))，但本用例前一行刚断言「第二句」进了输入框——它必然在屏幕上，
        // 两条断言互斥。改为认面板行首符号 ⤷：面板上该行必须消失，且输入框里的文字不带该前缀，判别力不变
        // （替身若只看不删，⤷ 第二句 仍留在面板上 → 红）。
        assertFalse(ViewScreen.of(v).contains("⤷ 第二句"), "面板上该消失");
        assertTrue(ViewScreen.of(v).contains("⤷ 第一句"), "面板上该留下");
        assertTrue(s.notice().contains("已撤回插话"), s.notice());
    }

    @Test void undoTwiceAppendsWithNewline(@TempDir Path root) {
        ConversationState s = new ConversationState(); Handler h = new Handler();
        CodeTuiView v = busyView(s, h);
        h.interject("第一句"); h.interject("第二句");
        v.feedKeyForTest(ctrlZ()); v.feedKeyForTest(ctrlZ());
        assertEquals("第二句\n第一句", v.inputTextForTest(), "再按一次撤前一条，追加不覆盖");
    }

    @Test void undoPrefersInterjectionOverQueued(@TempDir Path root) {
        ConversationState s = new ConversationState(); Handler h = new Handler();
        CodeTuiView v = busyView(s, h);
        h.interject("插话");
        s.enqueue("排队的", null);
        v.feedKeyForTest(ctrlZ());
        assertEquals("插话", v.inputTextForTest());
        assertEquals(1, s.queuedCount(), "排队消息不受影响");
    }

    @Test void undoFallsBackToQueuedWithSkill(@TempDir Path root) {
        ConversationState s = new ConversationState(); Handler h = new Handler();
        CodeTuiView v = busyView(s, h);
        s.enqueue("排队的", "git-commit-message");
        v.feedKeyForTest(ctrlZ());
        assertEquals("排队的", v.inputTextForTest());
        assertEquals("git-commit-message", v.pendingSkillForTest(), "skill 重新挂载");
        assertEquals(0, s.queuedCount());
        assertTrue(s.notice().contains("已撤回排队消息"), s.notice());
    }

    @Test void undoQueuedWhenIdle(@TempDir Path root) {
        ConversationState s = new ConversationState(); Handler h = new Handler();
        CodeTuiView v = new CodeTuiView(s, h, Path.of("."));
        s.enqueue("回合刚结束还在排队的", null);           // 空闲态（出队前的窗口）
        v.feedKeyForTest(ctrlZ());
        assertEquals("回合刚结束还在排队的", v.inputTextForTest(), "空闲态也能撤排队");
    }

    @Test void undoKeepsTurnRunning(@TempDir Path root) {
        ConversationState s = new ConversationState(); Handler h = new Handler();
        CodeTuiView v = busyView(s, h);
        h.interject("那句");
        v.feedKeyForTest(ctrlZ());
        assertFalse(s.isIdle(), "撤回不取消回合");
        assertEquals("", s.notice().replace("已撤回插话，可修改后重发", ""), "不得出现「已取消当前回合」：" + s.notice());
    }

    @Test void undoEmptyOnlyNotices(@TempDir Path root) {
        ConversationState s = new ConversationState(); Handler h = new Handler();
        CodeTuiView v = busyView(s, h);
        v.setInputForTest("草稿");
        v.feedKeyForTest(ctrlZ());
        assertEquals("草稿", v.inputTextForTest(), "无消息时输入框不变");
        assertTrue(s.notice().contains("没有可撤回的消息"), s.notice());
    }

    @Test void undoAppendsToExistingDraft(@TempDir Path root) {
        ConversationState s = new ConversationState(); Handler h = new Handler();
        CodeTuiView v = busyView(s, h);
        v.setInputForTest("正在打的草稿");
        h.interject("撤回的");
        v.feedKeyForTest(ctrlZ());
        assertEquals("正在打的草稿\n撤回的", v.inputTextForTest(), "追加不覆盖");
    }

    @Test void ctrlZCharNeverEntersInput(@TempDir Path root) {
        ConversationState s = new ConversationState(); Handler h = new Handler();
        CodeTuiView v = busyView(s, h);
        v.feedKeyForTest(ctrlZ());
        assertFalse(v.inputTextForTest().contains("\u001a"), "控制字符漏进输入框");
        assertEquals("", v.inputTextForTest());
    }

    @Test void helpListsCtrlZ(@TempDir Path root) {
        ConversationState s = new ConversationState(); Handler h = new Handler();
        CodeTuiView v = new CodeTuiView(s, h, Path.of("."));
        v.setInputForTest("/help"); v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER));
        List<String> lines = new ArrayList<>();
        for (ConversationState.OutputLine ol; (ol = s.pollPending()) != null; ) lines.add(ol.text());
        assertTrue(lines.stream().anyMatch(l -> l.contains("Ctrl+Z") && l.contains("撤回")), lines.toString());
    }
}
