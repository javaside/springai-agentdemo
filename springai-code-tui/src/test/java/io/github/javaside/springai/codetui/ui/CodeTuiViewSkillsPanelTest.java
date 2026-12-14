package io.github.javaside.springai.codetui.ui;

import dev.tamboui.text.Text;
import dev.tamboui.tui.event.KeyCode;
import dev.tamboui.tui.event.KeyEvent;
import io.github.javaside.springai.codetui.agent.seam.SubmitHandler;
import io.github.javaside.springai.codetui.agent.skill.SkillInfo;
import io.github.javaside.springai.codetui.agent.skill.SkillToggleResult;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * /skills 技能管理面板：启停、失败反馈、忙碌可开；/skill 只列启用项 + 发送前守卫；/reload 清单带禁用标记。
 *
 * <p>scrollback 走记录型 {@link ScrollbackPrinter.Sink}（同 {@code CodeTuiViewPlanTest}），
 * {@code tickForTest()} 跑一个 UI 批把 {@code pushInfo} 的行送到 sink 供断言。
 */
class CodeTuiViewSkillsPanelTest {

    /** 可编程桩：清单可变；setSkillEnabled 记录调用并按策略翻转清单 / 应答。 */
    private static final class SkillsStub implements SubmitHandler {
        volatile List<SkillInfo> skills = List.of();
        final List<String> toggled = new ArrayList<>();       // 记 "name=目标启用态"
        boolean persist = true;
        boolean apply = true;
        String lastSkill;
        String lastText;
        @Override public reactor.core.Disposable submit(String text) { return null; }
        @Override public reactor.core.Disposable submit(String text, String skillName) { lastText = text; lastSkill = skillName; return null; }
        @Override public List<SkillInfo> skills() { return skills; }
        @Override public SkillToggleResult setSkillEnabled(String name, boolean enabled) {
            toggled.add(name + "=" + enabled);
            if (apply) {
                skills = skills.stream()
                        .map(s -> s.name().equals(name) ? new SkillInfo(s.name(), s.description(), s.source(), enabled) : s)
                        .toList();
            }
            return new SkillToggleResult(apply, persist);
        }
    }

    /** 记录型 scrollback 接缝：真实运行时是 {@code runner().println}，这里收进内存列表供断言。 */
    private static final class RecordingSink implements ScrollbackPrinter.Sink {
        final List<String> lines = new ArrayList<>();
        @Override public void println(Text line)   { lines.add(line.rawContent()); }
        @Override public void println(String line) { lines.add(line); }
    }

    private static SkillInfo on(String name)  { return new SkillInfo(name, "描述" + name, "项目", true); }
    private static SkillInfo off(String name) { return new SkillInfo(name, "描述" + name, "项目", false); }

    private static void type(CodeTuiView v, String s) {
        for (char c : s.toCharArray()) v.feedKeyForTest(KeyEvent.ofChar(c));
    }
    private static void enter(CodeTuiView v) { v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER)); }
    private static void skills(CodeTuiView v) { type(v, "/skills"); enter(v); }
    private static CodeTuiView view(ConversationState s, SkillsStub h, RecordingSink sink) {
        return new CodeTuiView(s, h, Path.of("."), sink);
    }

    @Test
    void emptyCatalog_printsHintAndDoesNotOpen() {
        ConversationState s = new ConversationState();
        RecordingSink sink = new RecordingSink();
        CodeTuiView v = view(s, new SkillsStub(), sink);

        skills(v);
        v.tickForTest();

        assertFalse(v.managingSkillsForTest(), "无技能不弹面板");
        // 出口软折行会把长提示拆成两个物理行（一个 println = 一个物理行），拼回去再断言
        String scrolled = String.join("\n", sink.lines);
        assertTrue(scrolled.contains("当前没有可用技能") && scrolled.contains("/reload"),
                "空清单应打教学提示（往哪放 SKILL.md、/reload），实际：" + sink.lines);
    }

    @Test
    void rowsShowEnabledAndDisabledMarkers() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"), off("beta"));
        CodeTuiView v = view(new ConversationState(), h, new RecordingSink());

        skills(v);

        assertTrue(v.managingSkillsForTest());
        String screen = ViewScreen.of(v);
        assertTrue(screen.contains("✓ 1. alpha"), "启用项应标 ✓：" + screen);
        assertTrue(screen.contains("○ 2. beta"), "禁用项应标 ○：" + screen);
        assertTrue(screen.contains("Enter/空格 启用/禁用"), "标题应说明按键：" + screen);
    }

    /** 面板没开时不建行元素：scope 第二参每次 render eager 求值，别为关着的面板白建十几个 Text。 */
    @Test
    void managerChildrenAreEmptyWhilePanelClosed() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"), off("beta"));
        CodeTuiView v = view(new ConversationState(), h, new RecordingSink());

        assertEquals(0, v.skillsManagerChildrenForTest().length, "面板未打开时不应构建行元素");

        skills(v);
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ESCAPE));
        assertEquals(0, v.skillsManagerChildrenForTest().length, "Esc 关闭后同样不应构建行元素");
    }

    @Test
    void enterOnEnabledRowDisables() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"), off("beta"));
        CodeTuiView v = view(new ConversationState(), h, new RecordingSink());

        skills(v);
        enter(v);

        assertEquals(List.of("alpha=false"), h.toggled, "Enter 对启用项 = 禁用");
        assertTrue(ViewScreen.of(v).contains("○ 1. alpha"), "行内标记应即时翻转");
        assertTrue(v.managingSkillsForTest(), "切换后面板保持打开，方便连续操作");
    }

    @Test
    void spaceOnDisabledRowEnables() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"), off("beta"));
        CodeTuiView v = view(new ConversationState(), h, new RecordingSink());

        skills(v);
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.DOWN));
        v.feedKeyForTest(KeyEvent.ofChar(' '));

        assertEquals(List.of("beta=true"), h.toggled, "空格对禁用项 = 启用");
    }

    @Test
    void writeFailureShowsNotice() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"));
        h.persist = false;
        ConversationState s = new ConversationState();
        CodeTuiView v = view(s, h, new RecordingSink());

        skills(v);
        enter(v);

        assertEquals("已禁用 alpha（仅本次运行，写回 skills.json 失败）", s.notice(), "「以为记下了其实没有」必须显眼");
    }

    @Test
    void unknownSkillShowsNotice() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"));
        h.apply = false;
        ConversationState s = new ConversationState();
        CodeTuiView v = view(s, h, new RecordingSink());

        skills(v);
        enter(v);

        assertEquals("技能 alpha 不在当前清单中，未变更", s.notice());
    }

    @Test
    void escClosesPanel() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"));
        CodeTuiView v = view(new ConversationState(), h, new RecordingSink());

        skills(v);
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ESCAPE));

        assertFalse(v.managingSkillsForTest());
    }

    /** 刻意无忙碌闸门：切换只是快照替换 + 小文件写入，不摘连接不碰在飞调用。 */
    @Test
    void opensWhileBusy() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"));
        ConversationState s = new ConversationState();
        s.onTurnStarted(1);
        CodeTuiView v = view(s, h, new RecordingSink());

        skills(v);

        assertTrue(v.managingSkillsForTest(), "回合中也应能打开 /skills");
    }

    @Test
    void skillPickerListsOnlyEnabled() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"), off("beta"));
        CodeTuiView v = view(new ConversationState(), h, new RecordingSink());

        type(v, "/skill");
        enter(v);

        assertEquals(2, v.skillPickerChildrenForTest().length, "标题 + 仅启用项一行");
        assertFalse(ViewScreen.of(v).contains("beta"), "禁用项不得出现在 /skill 选择器");
    }

    @Test
    void allDisabled_skillPickerShowsNotice() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(off("beta"));
        ConversationState s = new ConversationState();
        CodeTuiView v = view(s, h, new RecordingSink());

        type(v, "/skill");
        enter(v);

        assertEquals("当前没有可用技能（已全部禁用，/skills 可启用）", s.notice());
        assertEquals(0, v.skillPickerChildrenForTest().length, "不应弹选择器");
    }

    /** 挂载后、发送前被禁用：本条消息不挂载、照常发送，并打 notice 说明。 */
    @Test
    void mountedThenDisabled_sendsWithoutSkillAndNotices() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"));
        ConversationState s = new ConversationState();
        CodeTuiView v = view(s, h, new RecordingSink());

        type(v, "/skill");
        enter(v);                                              // 补全菜单回车 → 打开选择器
        enter(v);                                              // 选择器回车 → 挂载高亮项 alpha
        assertEquals("alpha", v.pendingSkillForTest(), "前置：已挂载");
        skills(v);
        enter(v);                                              // 面板里禁用 alpha
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ESCAPE));
        type(v, "hi");
        enter(v);

        assertNull(h.lastSkill, "已禁用的技能不得随消息发送");
        assertEquals("技能 alpha 已禁用，本条消息未挂载它（/skills 可启用）", s.notice());
    }

    /** 挂载后禁用、发送前又启用：守卫读实时状态，技能照常挂载。 */
    @Test
    void mountedThenReEnabled_sendsWithSkill() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"));
        CodeTuiView v = view(new ConversationState(), h, new RecordingSink());

        type(v, "/skill");
        enter(v);                                              // 打开选择器
        enter(v);                                              // 挂载 alpha
        skills(v);
        enter(v);
        enter(v);                                              // 禁用再启用
        assertEquals(List.of("alpha=false", "alpha=true"), h.toggled);
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ESCAPE));
        type(v, "hi");
        enter(v);

        assertEquals("alpha", h.lastSkill, "发送前已重新启用 → 技能照常挂载");
    }

    /** 面板打开后清单在按键之间变短：高亮下标被夹到最后一个有效项，不抛异常。 */
    @Test
    void indexClampedWhenCatalogShrinks() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("a"), on("b"), on("c"));
        CodeTuiView v = view(new ConversationState(), h, new RecordingSink());

        skills(v);
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.DOWN));
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.DOWN));       // 高亮 c
        h.skills = List.of(on("a"));                           // 两次按键之间清单变短
        enter(v);

        assertEquals(List.of("a=false"), h.toggled, "越界下标应被夹到最后一个有效项");
    }

    /**
     * 禁用的正好是已挂载的技能：挂载<b>保留</b>（用户可能再启用，发送时现查），但 🎯 标签得说实话——
     * 不再承诺「发送时自动加载」；再启用后标签恢复原文。
     */
    @Test
    void disablingMountedSkill_tagTellsTheTruthButKeepsMount() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"));
        CodeTuiView v = view(new ConversationState(), h, new RecordingSink());

        type(v, "/skill");
        enter(v);
        enter(v);                                              // 挂载 alpha
        assertTrue(ViewScreen.of(v).contains("发送时自动加载"), "前置：启用态标签");
        skills(v);
        enter(v);                                              // 禁用 alpha

        assertEquals("alpha", v.pendingSkillForTest(), "禁用不丢挂载：发送时现查，再启用仍能带上");
        String screen = ViewScreen.of(v);
        assertTrue(screen.contains("已禁用，发送时不会加载"), "标签应如实说明已禁用：" + screen);
        assertFalse(screen.contains("发送时自动加载"), "禁用态下不该继续承诺自动加载：" + screen);

        enter(v);                                              // 再启用
        assertTrue(ViewScreen.of(v).contains("发送时自动加载"), "再启用后标签恢复原文");
    }

    /** /queue 空闲时等价于发送：挂着已禁用技能 → 不挂载、打 notice（与普通发送同一守卫）。 */
    @Test
    void queueWithDisabledMountedSkill_noticesAndSendsWithoutSkill() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"));
        ConversationState s = new ConversationState();
        CodeTuiView v = view(s, h, new RecordingSink());

        type(v, "/skill");
        enter(v);
        enter(v);                                              // 挂载 alpha
        skills(v);
        enter(v);                                              // 禁用 alpha
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ESCAPE));
        v.setInputForTest("/queue hi");
        enter(v);

        assertEquals("hi", h.lastText);
        assertNull(h.lastSkill, "/queue 不得把已禁用的技能带出去");
        assertEquals("技能 alpha 已禁用，本条消息未挂载它（/skills 可启用）", s.notice());
    }

    /** 排队期间技能被禁用：出队时同一守卫——不挂载、打 notice。 */
    @Test
    void dequeueWithSkillDisabledWhileQueued_noticesAndSendsWithoutSkill() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"));
        ConversationState s = new ConversationState();
        CodeTuiView v = view(s, h, new RecordingSink());

        type(v, "/skill");
        enter(v);
        enter(v);                                              // 挂载 alpha
        s.onTurnStarted(1);                                    // 回合在飞 → 带技能的消息走排队
        v.setInputForTest("hi");
        enter(v);
        assertEquals(1, s.queuedCount(), "前置：已排队");
        skills(v);                                             // 回合中也能开面板
        enter(v);                                              // 禁用 alpha
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ESCAPE));
        s.onTurnComplete(1);
        v.tickForTest();                                       // 空闲批出队

        assertEquals("hi", h.lastText, "出队应照常发送正文");
        assertNull(h.lastSkill, "出队不得把排队期间被禁用的技能带出去");
        assertEquals("技能 alpha 已禁用，本条消息未挂载它（/skills 可启用）", s.notice());
    }

    @Test
    void reloadPrintsDisabledMarker() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"), off("beta"));
        RecordingSink sink = new RecordingSink();
        CodeTuiView v = view(new ConversationState(), h, sink);

        type(v, "/reload");
        enter(v);
        v.tickForTest();

        assertTrue(sink.lines.stream().anyMatch(l -> l.contains("○ beta") && l.contains("已禁用")),
                "禁用项应带 ○ 与「已禁用」标记，实际：" + sink.lines);
        assertTrue(sink.lines.stream().anyMatch(l -> l.contains("当前 2 个技能（1 个已禁用）")),
                "摘要行应报禁用数，实际：" + sink.lines);
    }
}
