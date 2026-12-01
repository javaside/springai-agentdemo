package io.github.javaside.springai.codetui.ui;

import dev.tamboui.tui.event.KeyCode;
import dev.tamboui.tui.event.KeyEvent;
import dev.tamboui.tui.event.KeyModifiers;
import dev.tamboui.toolkit.event.EventResult;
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
        // 反向守卫：输入框上方没挂过技能就没有「替换」可言—— notice 若无条件拼这句，上面那条 contains 断不出
        assertFalse(s.notice().contains("替换"), "未发生覆盖时不得提「替换」：" + s.notice());
    }

    /**
     * spec §5.6：撤回的排队消息带 skill、而输入框上方<b>已挂</b>另一个 skill 时，以撤回的为准（覆盖），
     * 但被顶掉的旧 skill 不能静默消失——技能标签只是换了个名，用户看不出原来那个去哪了，notice 必须点名谁换了谁。
     */
    @Test void undoQueuedSkillReplacesMountedSkillAndSaysSo(@TempDir Path root) {
        ConversationState s = new ConversationState(); Handler h = new Handler();
        CodeTuiView v = busyView(s, h);
        v.mountSkillForTest("skill-a");                 // 输入框上方已挂一个技能（/skill 的效果）
        s.enqueue("排队的", "skill-b");
        v.feedKeyForTest(ctrlZ());
        assertEquals("排队的", v.inputTextForTest());
        assertEquals("skill-b", v.pendingSkillForTest(), "撤回的 skill 覆盖已挂载的（更晚的操作，spec §5.6）");
        assertTrue(s.notice().contains("替换"), "覆盖必须在 notice 里说明，不得静默丢弃旧 skill：" + s.notice());
        assertTrue(s.notice().contains("skill-b") && s.notice().contains("skill-a"),
                "说明要点名新、旧两个 skill，不能只说一句「已替换」：" + s.notice());
    }

    /** 同名 skill 落回自己头上不算替换：标签没变，notice 不得谎称换了人。 */
    @Test void undoQueuedSameSkillAsMountedIsNotAReplacement(@TempDir Path root) {
        ConversationState s = new ConversationState(); Handler h = new Handler();
        CodeTuiView v = busyView(s, h);
        v.mountSkillForTest("skill-a");
        s.enqueue("排队的", "skill-a");
        v.feedKeyForTest(ctrlZ());
        assertEquals("skill-a", v.pendingSkillForTest());
        assertFalse(s.notice().contains("替换"), s.notice());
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
        // 无消息也必须吞键：分支若改回 UNHANDLED，Ctrl+Z 就漏给 textArea（控制键进编辑器比无反馈更糟，
        // 与 Ctrl+X 同理）。单看输入框/notice 测不出这一区别——TamboUI 的 TextArea 自己会丢弃 Ctrl+字母，
        // 所以直接断言 feedKeyForTest 透传回来的 onInputKey 结果。
        assertEquals(EventResult.HANDLED, v.feedKeyForTest(ctrlZ()), "无消息时也吞键");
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

    /**
     * 回溯态下 Ctrl+Z：撤回改写了输入框，就必须同时退出回溯态。否则再按 ↓ 时 {@code recallNext}
     * 会用 {@code histDraft}/历史条目整体 {@code setText}，刚撤回到输入框的那句话凭空消失。
     */
    @Test void undoExitsHistoryRecallSoDownKeepsRefill(@TempDir Path root) {
        ConversationState s = new ConversationState(); Handler h = new Handler();
        CodeTuiView v = busyView(s, h);
        v.setInputForTest("历史那句");
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER));     // 忙时 Enter → 进 ↑↓ 历史，同时成为一条插话
        h.interject("要撤回的");
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.UP));
        assertEquals("历史那句", v.inputTextForTest(), "前置：↑ 已回溯到历史");
        v.feedKeyForTest(ctrlZ());
        assertEquals("历史那句\n要撤回的", v.inputTextForTest(), "撤回追加到（正被回溯显示的）文本之后");
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.DOWN));
        assertEquals("历史那句\n要撤回的", v.inputTextForTest(),
                "撤回后 ↓ 不得用回溯态的旧草稿整体覆盖输入框——那会把刚撤回的话弄丢");
    }

    @Test void ctrlZCharNeverEntersInput(@TempDir Path root) {
        ConversationState s = new ConversationState(); Handler h = new Handler();
        CodeTuiView v = busyView(s, h);
        // 「吞键」的直接断言：feedKeyForTest 返回的就是 onInputKey 的 EventResult。下面两条输入框断言
        // 只能守库漂移（TextArea 当前会丢弃 Ctrl+字母，分支返回 UNHANDLED 它们照样绿），杀不死「不吞键」变异。
        assertEquals(EventResult.HANDLED, v.feedKeyForTest(ctrlZ()), "Ctrl+Z 必须被拦下，不得转交 textArea");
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
