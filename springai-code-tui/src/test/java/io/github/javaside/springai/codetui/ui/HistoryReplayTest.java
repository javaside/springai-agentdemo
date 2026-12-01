package io.github.javaside.springai.codetui.ui;

import io.github.javaside.springai.codetui.agent.goal.GoalPhase;
import io.github.javaside.springai.codetui.agent.goal.GoalStateSnapshot;
import io.github.javaside.springai.codetui.agent.goal.GoalText;
import io.github.javaside.springai.codetui.agent.goal.PauseReason;
import io.github.javaside.springai.codetui.agent.interjection.InterjectionText;
import io.github.javaside.springai.codetui.ui.ConversationState.OutputLine;
import io.github.javaside.springai.codetui.ui.ConversationState.OutputLine.Kind;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** -c 恢复回放：历史消息 → scrollback 行。校验类型/顺序/跳过 SYSTEM/工具紧凑标记。 */
class HistoryReplayTest {

    @Test
    void emptyOrNullYieldsNoLines() {
        assertTrue(HistoryReplay.toReplayLines(null).isEmpty());
        assertTrue(HistoryReplay.toReplayLines(List.of()).isEmpty());
        assertEquals(0, HistoryReplay.userTurns(null));
    }

    @Test
    void systemMessageIsSkipped() {
        List<OutputLine> out = HistoryReplay.toReplayLines(List.of(new SystemMessage("grounding 提示，不该显示")));
        assertTrue(out.isEmpty(), "SYSTEM 应被跳过");
    }

    @Test
    void userRendersAsBlankSpacerThenPromptBlock() {
        List<OutputLine> out = HistoryReplay.toReplayLines(List.of(new UserMessage("帮我看下 bug")));
        assertEquals(2, out.size());
        assertEquals(Kind.ASSISTANT, out.get(0).kind());
        assertEquals("", out.get(0).text(), "回合间留白");
        assertEquals(Kind.USER, out.get(1).kind());
        assertEquals("› 帮我看下 bug", out.get(1).text());
    }

    @Test
    void userWithInjectedSkillInstructionShowsOnlyOriginalText() {
        // 会话持久化的是 injectSkill 注入后的有效文本；回放须只显示用户原文（与实时 onUserMessage 一致）。
        String stored = "<skill_instruction>\nBase directory: /skills/x\n\n# Systematic Debugging\n\n正文若干行\n</skill_instruction>\n\n帮我排查这个 bug";
        List<OutputLine> out = HistoryReplay.toReplayLines(List.of(new UserMessage(stored)));
        assertEquals(2, out.size());
        assertEquals(Kind.USER, out.get(1).kind());
        assertEquals("› 帮我排查这个 bug", out.get(1).text(), "只留用户原文，剥掉 skill_instruction 块");
    }

    @Test
    void stripSkillInstructionLeavesPlainUserTextUntouched() {
        assertEquals("普通消息", HistoryReplay.stripSkillInstruction("普通消息"));
        assertEquals("", HistoryReplay.stripSkillInstruction(""));
        // 只有开头是注入标记才剥；正文里偶然含该字样不受影响
        assertEquals("聊聊 <skill_instruction> 这个标签",
                HistoryReplay.stripSkillInstruction("聊聊 <skill_instruction> 这个标签"));
    }

    @Test
    void stripSkillInstructionEmptyUserTextAfterSkill() {
        // 用户仅触发 /skill、未附带正文：剥完为空，与实时空用户块一致
        String stored = "<skill_instruction>\nbody\n</skill_instruction>\n\n";
        assertEquals("", HistoryReplay.stripSkillInstruction(stored));
    }

    @Test
    void assistantTextThenToolCallRenderCompactly() {
        AssistantMessage am = AssistantMessage.builder()
                .content("我来排查")
                .toolCalls(List.of(new AssistantMessage.ToolCall("c1", "function", "Grep", "{\"pattern\":\"foo\"}")))
                .build();
        List<OutputLine> out = HistoryReplay.toReplayLines(List.of(am));
        assertEquals(2, out.size());
        assertEquals(Kind.ASSISTANT, out.get(0).kind());
        assertEquals("我来排查", out.get(0).text());
        assertEquals(Kind.TOOL_START, out.get(1).kind());
        assertEquals("Grep", out.get(1).toolName());
        assertTrue(out.get(1).text().startsWith("⏺ Grep"), "工具调用紧凑标记：" + out.get(1).text());
        assertEquals(null, out.get(1).raw(), "raw=null 不重绘 diff");
    }

    @Test
    void multiLineAssistantSplitsPerLine() {
        // 多行 markdown 正文必须拆成「一行一 OutputLine」，否则 printer.assistant 会塌成一行截断。
        AssistantMessage am = new AssistantMessage("第一行\n\n### 标题\n- 项目 A");
        List<OutputLine> out = HistoryReplay.toReplayLines(List.of(am));
        assertEquals(List.of("第一行", "", "### 标题", "- 项目 A"), out.stream().map(OutputLine::text).toList());
        assertTrue(out.stream().allMatch(o -> o.kind() == Kind.ASSISTANT));
    }

    @Test
    void toolResponseRendersAsCompletionMarker() {
        ToolResponseMessage trm = ToolResponseMessage.builder()
                .responses(List.of(new ToolResponseMessage.ToolResponse("c1", "Grep", "3 matches")))
                .build();
        List<OutputLine> out = HistoryReplay.toReplayLines(List.of(trm));
        assertEquals(1, out.size());
        assertEquals(Kind.TOOL_OK, out.get(0).kind());
        assertEquals("  ⎿ Grep ✓", out.get(0).text());
    }

    @Test
    void assistantWithBlankTextButToolCallsOmitsEmptyTextLine() {
        AssistantMessage am = AssistantMessage.builder()
                .content("   ")
                .toolCalls(List.of(new AssistantMessage.ToolCall("c1", "function", "Task", "{}")))
                .build();
        List<OutputLine> out = HistoryReplay.toReplayLines(List.of(am));
        assertEquals(1, out.size(), "空白正文不产生行，只剩工具标记");
        assertEquals(Kind.TOOL_START, out.get(0).kind());
    }

    /** 引用块要渲成一行可读的，否则 -c 之后满屏机器格式。 */
    @Test
    void referenceBlockBecomesSingleReadableLine() {
        String stored = "看下这个报错\n"
                + "[file reference]\nid: sha256:abcd\nkind: image\nmime_type: image/png\n"
                + "size_bytes: 1234\ndimensions: 1440x900\nname: bug.png\n"
                + "path: docs/bug.png\ndelivery: not_in_view\nreason: x\n[/file reference]";
        String shown = HistoryReplay.stripFileReferences(stored);
        assertTrue(shown.contains("📎 bug.png"), shown);
        assertTrue(shown.contains("1440×900"), shown);
        assertFalse(shown.contains("[file reference]"), "机器格式漏出来了：" + shown);
        assertTrue(shown.startsWith("看下这个报错"), "正文被动了：" + shown);
    }

    /** 多个引用块各渲一行。 */
    @Test
    void multipleReferenceBlocksEachBecomeOneLine() {
        String one = "[file reference]\nkind: image\nname: a.png\ndimensions: 10x10\n"
                + "path: a.png\n[/file reference]";
        String two = one.replace("a.png", "b.png");
        String shown = HistoryReplay.stripFileReferences("对比\n" + one + "\n" + two);
        assertTrue(shown.contains("📎 a.png"), shown);
        assertTrue(shown.contains("📎 b.png"), shown);
        assertFalse(shown.contains("[/file reference]"), shown);
    }

    /** 没有引用块时原样返回——不该给普通消息加工。 */
    @Test
    void plainTextIsUntouched() {
        assertEquals("普通消息", HistoryReplay.stripFileReferences("普通消息"));
    }

    /** 残缺块（只有开标记）保底原样，不误删后面的正文——与 stripSkillInstruction 同纪律。 */
    @Test
    void unterminatedBlockIsLeftAloneRatherThanEatingTheRest() {
        String broken = "看这个\n[file reference]\nkind: image";
        assertEquals(broken, HistoryReplay.stripFileReferences(broken));
    }

    /**
     * 接线断言：走公开入口 toReplayLines 验证 USER 分支<b>确实调用</b>了剥离。
     *
     * <p>上面四条测的是纯函数，即便忘了在 USER 分支接上也照样全绿——本项目在期 1
     * 抓到过这类「不会失败的测试」，故这条单独把接线钉死。
     */
    @Test
    void userBranchActuallyStripsReferenceBlocks() {
        String stored = "看下这个报错\n"
                + "[file reference]\nid: sha256:abcd\nkind: image\nmime_type: image/png\n"
                + "size_bytes: 1234\ndimensions: 1440x900\nname: bug.png\n"
                + "path: docs/bug.png\ndelivery: not_in_view\nreason: x\n[/file reference]";
        List<OutputLine> out = HistoryReplay.toReplayLines(List.of(new UserMessage(stored)));
        assertEquals(2, out.size());
        assertEquals(Kind.USER, out.get(1).kind());
        String shown = out.get(1).text();
        assertFalse(shown.contains("[file reference]"), "USER 分支没接上剥离：" + shown);
        assertFalse(shown.contains("delivery:"), "USER 分支没接上剥离：" + shown);
        assertTrue(shown.contains("📎 bug.png (1440×900)"), shown);
        assertTrue(shown.startsWith("› 看下这个报错"), shown);
    }

    /** 技能注入 + 引用块共存：两者都要剥掉，剩纯原文 + 📎 行。 */
    @Test
    void skillInstructionAndReferenceBlockAreBothStripped() {
        String stored = "<skill_instruction>\nbody\n</skill_instruction>\n\n看图\n"
                + "[file reference]\nkind: image\nname: a.png\ndimensions: 10x10\n"
                + "path: a.png\n[/file reference]";
        List<OutputLine> out = HistoryReplay.toReplayLines(List.of(new UserMessage(stored)));
        assertEquals("› 看图\n📎 a.png (10×10)", out.get(1).text());
    }

    // ── 插话包裹 ──

    /**
     * 落库的插话是 {@code InterjectingChatModel.wrapText} 包裹后的文本，里面那段
     * <b>给模型的行为指引</b>不是用户说的话。不剥的话 {@code -c} 之后它会被当成用户原话回放出来。
     *
     * <p>与 {@code <skill_instruction>} / 引用块同一条不变量：会话持久化的是「注入后」的有效文本，
     * 实时 UI 只显示用户原文，回放须一致。前两者都装了护栏，插话这次漏了。
     */
    @Test
    void interjectionWrapperIsStripped() {
        String stored = "[interjection]\n用户在任务执行中插话，未完成的工作仍在进行中。\n"
                + "若与当前方向冲突就调整，否则先把手头的做完。\n---\n先别改那个文件\n[/interjection]";
        List<OutputLine> out = HistoryReplay.toReplayLines(List.of(new UserMessage(stored)));
        assertEquals("› 先别改那个文件", out.get(1).text());
    }

    /** 同回合两次插话会被合并成一条落库（中间是换行），剥完须两句都在。 */
    @Test
    void mergedInterjectionsKeepAllLines() {
        String stored = "[interjection]\n用户在任务执行中插话，未完成的工作仍在进行中。\n"
                + "若与当前方向冲突就调整，否则先把手头的做完。\n---\n先别改那个文件\n再看一眼配置\n[/interjection]";
        List<OutputLine> out = HistoryReplay.toReplayLines(List.of(new UserMessage(stored)));
        assertEquals("› 先别改那个文件\n再看一眼配置", out.get(1).text());
    }

    /**
     * 往返一致：{@code unwrap(wrap(x)) == x}。这是防「包裹改了、拆包裹没跟着改」漂移的那道闸——
     * 上面那几条用的是<b>硬编码</b>的落库样本（回放要认得住旧会话），单靠它们，
     * 有人改了 {@code wrap} 的格式时不会有任何测试变红。
     */
    @Test
    void wrapAndUnwrapRoundTrip() {
        for (String raw : List.of("先别改那个文件", "多行\n第二行", "带 --- 分隔符的原话", "[interjection] 假标签")) {
            assertEquals(raw, InterjectionText.unwrap(InterjectionText.wrap(raw)), "往返丢字：" + raw);
        }
    }

    /** 插话是回合<b>进行中</b>补的一条 user 消息，属于当时那一轮，不该让「已恢复 N 轮」多算。 */
    @Test
    void interjectionDoesNotCountAsAUserTurn() {
        List<Message> history = List.of(
                new UserMessage("问题一"),
                new AssistantMessage("答一"),
                new UserMessage(InterjectionText.wrap("等一下，换个方向")),
                new AssistantMessage("好"));
        assertEquals(1, HistoryReplay.userTurns(history), "插话被算成了一轮新对话");
    }

    /** 普通用户消息里恰好出现这个词，不能被误当成包裹剥掉正文。 */
    @Test
    void plainTextMentioningTheTagIsUntouched() {
        assertEquals("聊聊 [interjection] 这个标签",
                InterjectionText.unwrap("聊聊 [interjection] 这个标签"));
        assertEquals("普通消息", InterjectionText.unwrap("普通消息"));
        assertEquals("", InterjectionText.unwrap(""));
    }

    /** 残缺块（有开无闭）保底原样，不误删后面的正文——与另两个 strip 同纪律。 */
    @Test
    void truncatedInterjectionBlockIsLeftAsIs() {
        String broken = "[interjection]\n指引\n---\n话说了一半";
        assertEquals(broken, InterjectionText.unwrap(broken));
    }

    /** 没有 --- 分隔（格式变过 / 手改过历史）时同样保底原样，绝不猜哪一段是用户原话。 */
    @Test
    void interjectionWithoutSeparatorIsLeftAsIs() {
        String odd = "[interjection]\n只有一段话\n[/interjection]";
        assertEquals(odd, InterjectionText.unwrap(odd));
    }

    @Test
    void fullTurnOrderingAndUserTurnCount() {
        List<Message> history = List.of(
                new SystemMessage("sys"),
                new UserMessage("问题一"),
                new AssistantMessage("答一"),
                new UserMessage("问题二"),
                new AssistantMessage("答二"));
        List<OutputLine> out = HistoryReplay.toReplayLines(history);
        // 两轮：每轮 留白+USER + ASSISTANT = 3 行；SYSTEM 跳过
        assertEquals(6, out.size());
        assertEquals(List.of(Kind.ASSISTANT, Kind.USER, Kind.ASSISTANT, Kind.ASSISTANT, Kind.USER, Kind.ASSISTANT),
                out.stream().map(OutputLine::kind).toList());
        assertEquals(2, HistoryReplay.userTurns(history), "用户轮数");
    }

    // ── goal 合成消息（自动轮 / 评估结论标记，Task 13） ──

    /**
     * 自动轮的 user message 以 {@code [goal 继续 N/M]} 开头（GoalText.continuePrefix）。
     * 它是 goal 驱动的合成消息、不是用户说的话——回放不得渲成用户块（否则 {@code -c} 之后
     * 满屏重复的循环 prompt 正文），只渲一行 INFO 指路。
     */
    @Test
    void autoTurnMessageRendersAsSingleInfoLine() {
        String stored = GoalText.continuePrefix(2, 25)
                + "\n目标：迁移完成且测试全绿\n评估器结论（上一轮）：还差登录页\n\n请继续推进。……";
        List<OutputLine> out = HistoryReplay.toReplayLines(List.of(new UserMessage(stored)));
        assertEquals(1, out.size(), "自动轮只渲一行（不重放正文）");
        assertEquals(Kind.INFO, out.get(0).kind());
        assertEquals("◎ goal 继续（自动轮，详情见评估轨迹）", out.get(0).text());
    }

    /** 评估结论合成块（appendEvaluationEvent 落库形态）：一行 INFO 渲 unwrap 后的「结论：原因」。 */
    @Test
    void evalMarkerRendersAsSingleInfoLine() {
        String stored = GoalText.wrapEvaluation("UNSATISFIED", "还差登录页");
        List<OutputLine> out = HistoryReplay.toReplayLines(List.of(new UserMessage(stored)));
        assertEquals(1, out.size(), "评估结论只渲一行（不重放为用户消息）");
        assertEquals(Kind.INFO, out.get(0).kind());
        assertEquals("◎ goal 评估：UNSATISFIED：还差登录页", out.get(0).text());
    }

    /** 终局结论同样一行 INFO——恢复时能看出「上次是怎么结束的」。 */
    @Test
    void evalMarkerWithSatisfiedVerdictAlsoRenders() {
        String stored = GoalText.wrapEvaluation("SATISFIED", "全部测试通过");
        List<OutputLine> out = HistoryReplay.toReplayLines(List.of(new UserMessage(stored)));
        assertEquals(1, out.size());
        assertEquals("◎ goal 评估：SATISFIED：全部测试通过", out.get(0).text());
    }

    /**
     * goal 合成消息都不是用户对话轮：自动轮与评估结论标记若计入，「已恢复 N 轮对话」会被
     * 循环轮次撑大——与插话同一条不变量（合成消息 ≠ 用户说话）。
     */
    @Test
    void goalSyntheticMessagesDoNotCountAsUserTurns() {
        List<Message> history = List.of(
                new UserMessage("问题一"),
                new UserMessage(GoalText.continuePrefix(1, 25) + "\n目标：迁移"),
                new AssistantMessage("推进中"),
                new UserMessage(GoalText.wrapEvaluation("UNSATISFIED", "还差登录页")));
        assertEquals(1, HistoryReplay.userTurns(history), "自动轮与评估标记都不得计入用户轮数");
    }

    /** 头部检测：历史里有任一 goal 痕迹（自动轮或评估标记）即视为「上次有未完成 goal」。 */
    @Test
    void hasGoalTracesDetectsBothMarkers() {
        assertTrue(HistoryReplay.hasGoalTraces(List.of(
                new UserMessage("问题一"),
                new UserMessage(GoalText.continuePrefix(3, 25) + "\n目标：迁移"))));
        assertTrue(HistoryReplay.hasGoalTraces(List.of(
                new UserMessage(GoalText.wrapEvaluation("UNSATISFIED", "还差登录页")))));
        assertFalse(HistoryReplay.hasGoalTraces(List.of(
                new UserMessage("问题一"), new AssistantMessage("答一"))));
        assertFalse(HistoryReplay.hasGoalTraces(null));
        assertFalse(HistoryReplay.hasGoalTraces(List.of()));
    }

    /**
     * 恢复提示接线（ConversationState.replayHistory）：goal 只活在进程内存态（spec §1 决策
     * 「退出即失」），恢复的历史里有痕迹就说明上次有个没跑完的 goal、它已经不在了——
     * 不说清楚，用户会一直等一个永远不会来的自动轮。无 goal 痕迹时不得多出这行。
     */
    @Test
    void replayHistoryAppendsGoalInvalidatedNoticeOnlyWhenTracesPresent() {
        ConversationState withGoal = new ConversationState();
        withGoal.replayHistory(List.of(
                new UserMessage("问题一"),
                new AssistantMessage("答一"),
                new UserMessage(GoalText.continuePrefix(1, 25) + "\n目标：迁移"),
                new AssistantMessage("推进中")));
        List<String> lines = drainPending(withGoal);
        assertTrue(lines.stream().anyMatch(l -> l.contains("上次会话有未完成 goal，已失效")),
                "应有一行失效提示，实际：" + lines);

        ConversationState withoutGoal = new ConversationState();
        withoutGoal.replayHistory(List.of(
                new UserMessage("问题一"), new AssistantMessage("答一")));
        assertTrue(drainPending(withoutGoal).stream().noneMatch(l -> l.contains("goal")),
                "无 goal 痕迹不得多出提示行");
    }

    /**
     * 跨会话恢复接线（spec §3.5）：目标会话 metadata 带快照时，{@code -c} / {@code /resume} 把 goal 恢复成
     * {@code PAUSED(RESTORED)}，回放头部改打恢复提示行（条件 + N/M 轮 + 两个出口）——<b>不得再说「已失效」</b>：
     * goal 没失效，它就在那儿等 {@code /goal-resume}。
     *
     * <p>两个出口分开断：spec 文案「已暂停，/goal-resume 继续 · /goal-stop 放弃」里，/goal-resume 与 /goal-stop
     * 是一对——只断前者，「删掉 /goal-stop 放弃」的变异（用户看不出怎么放弃一个已恢复的 goal）杀不死。
     */
    @Test void restoredGoalPrintsResumeHintInsteadOfExpired() {
        ConversationState s = new ConversationState();
        GoalStateSnapshot restored = new GoalStateSnapshot(GoalPhase.PAUSED, PauseReason.RESTORED, "迁移完成", 3, 25,
                0, 0, 0, Instant.now(), List.of(), "");
        s.replayHistory(List.of(new UserMessage(GoalText.continuePrefix(1, 25) + "\n目标：迁移完成"), new AssistantMessage("做了一半")),
                "已恢复上次会话", restored);
        List<String> lines = drainPending(s);
        assertTrue(lines.stream().anyMatch(l -> l.contains("上次会话有未完成的 goal") && l.contains("迁移完成")
                && l.contains("3/25") && l.contains("已暂停") && l.contains("/goal-resume 继续") && l.contains("/goal-stop 放弃")),
                "恢复提示行（含「已暂停」与 /goal-resume / /goal-stop 两个出口），实际：" + lines);
        assertTrue(lines.stream().noneMatch(l -> l.contains("已失效")), "有快照不得再说已失效，实际：" + lines);
    }

    /**
     * 终态快照（SATISFIED/CLEARED…）原样恢复：不打印任何 goal <b>提示行</b>——终态报告面板（裸 /goal）可查，回放头部不铺。
     *
     * <p>断言口径说明：简报原文是 {@code noneMatch(contains("goal"))}，但历史里的自动轮消息本身就回放成
     * 「◎ goal 继续（自动轮，详情见评估轨迹）」一行（{@link #autoTurnMessageRendersAsSingleInfoLine}），那是历史正文的
     * 如实回放、不是提示行，按原文写法实现正确也必红（实测）。故改为对<b>两类提示行各自的独有片段</b>分别断不出现：
     * 恢复行的「/goal-resume」与兜底行的「已失效」——两者在历史正文回放里都不会出现，且任一分支误打都能单独杀死。
     * 消息列表必须带自动轮痕迹——否则 {@code hasGoalTraces} 为 false、根本走不到「终态不打」那条分诊。
     *
     * <p>探针不能用「上次会话有未完成 goal」：恢复行的原文是「上次会话有未完成的<b>goal</b>」（多个「的」），
     * 该探针只匹配得了「已失效」兜底行——「终态分支改打恢复行」的变异在它眼皮底下照过。
     */
    @Test void terminalRestoredPrintsNoGoalLine() {
        ConversationState s = new ConversationState();
        GoalStateSnapshot done = new GoalStateSnapshot(GoalPhase.SATISFIED, null, "迁移完成", 3, 25,
                0, 0, 0, Instant.now(), List.of(), "全绿");
        s.replayHistory(List.of(new UserMessage(GoalText.continuePrefix(1, 25)), new AssistantMessage("ok")),
                "已恢复上次会话", done);
        List<String> lines = drainPending(s);
        assertTrue(lines.stream().anyMatch(l -> l.contains("◎ goal 继续")), "前置：历史带 goal 痕迹且已回放，实际：" + lines);
        assertTrue(lines.stream().noneMatch(l -> l.contains("/goal-resume")),
                "终态不打恢复提示行（探针取恢复行独有的 /goal-resume），实际：" + lines);
        assertTrue(lines.stream().noneMatch(l -> l.contains("已失效")),
                "终态也不得退回「已失效」兜底，实际：" + lines);
    }

    /** 无快照（旧版本会话 / 解析失败）但有痕迹：仍走原「已失效」提示——兜底路径不变。 */
    @Test void nullSnapshotKeepsLegacyExpiredLine() {
        ConversationState s = new ConversationState();
        s.replayHistory(List.of(new UserMessage(GoalText.continuePrefix(1, 25)), new AssistantMessage("ok")),
                "已恢复上次会话", null);
        assertTrue(drainPending(s).stream().anyMatch(l -> l.contains("已失效")), "无快照有痕迹 → 旧会话仍走已失效");
    }

    /**
     * 终审 Minor #2：回放正文为空（历史只剩 SYSTEM 消息 / 空事件表）但 goal 已恢复成 {@code PAUSED(RESTORED)} 时，
     * 恢复提示行仍须打。修前 {@code if (body.isEmpty()) return;} 挡在 goal 分诊<b>之前</b>——用户面对一个就在那儿、
     * 正等 {@code /goal-resume} 的 goal，却得不到任何提示（而 {@code /goal} 面板之外再无入口可发现它）。
     * 头行 + 提示行 + 尾行照打（正文为空）；提示行的两个出口分开断（同 {@link #restoredGoalPrintsResumeHintInsteadOfExpired}）。
     *
     * <p>对照：正文为空且<b>没有</b>恢复提示（无快照 / 终态快照）→ 仍一个字不打——原早返回语义只对 RESTORED 让路，
     * 不是整体拆掉（否则每次 -c 打开空会话都会凭空多出头尾两行）。
     */
    @Test void restoredHintPrintsEvenWhenBodyIsEmpty() {
        ConversationState s = new ConversationState();
        GoalStateSnapshot restored = new GoalStateSnapshot(GoalPhase.PAUSED, PauseReason.RESTORED, "迁移完成", 3, 25,
                0, 0, 0, Instant.now(), List.of(), "");
        s.replayHistory(List.of(new SystemMessage("只剩 grounding 提示，toReplayLines 跳过")), "已恢复上次会话", restored);
        List<String> lines = drainPending(s);
        assertEquals(3, lines.size(), "正文为空：恰头行 + 提示行 + 尾行，实际：" + lines);
        assertTrue(lines.get(0).startsWith("↺ 已恢复上次会话（0 轮对话）"), "头行照打，实际：" + lines.get(0));
        assertTrue(lines.get(1).contains("上次会话有未完成的 goal") && lines.get(1).contains("迁移完成")
                && lines.get(1).contains("3/25") && lines.get(1).contains("/goal-resume 继续") && lines.get(1).contains("/goal-stop 放弃"),
                "恢复提示行不受正文为空影响（含两个出口），实际：" + lines.get(1));
        assertTrue(lines.get(2).contains("以上为历史"), "尾行照打，实际：" + lines.get(2));

        ConversationState noSnapshot = new ConversationState();
        noSnapshot.replayHistory(List.of(), "已恢复上次会话", null);
        assertTrue(drainPending(noSnapshot).isEmpty(), "空正文 + 无快照：仍什么都不打");
        ConversationState terminal = new ConversationState();
        terminal.replayHistory(List.of(), "已恢复上次会话", new GoalStateSnapshot(GoalPhase.SATISFIED, null, "迁移完成", 3, 25,
                0, 0, 0, Instant.now(), List.of(), "全绿"));
        assertTrue(drainPending(terminal).isEmpty(), "空正文 + 终态快照：仍什么都不打（终态不打印）");
    }

    private static List<String> drainPending(ConversationState s) {
        List<String> lines = new java.util.ArrayList<>();
        for (OutputLine ol; (ol = s.pollPending()) != null; ) {
            lines.add(ol.text());
        }
        return lines;
    }

    // ── -c 恢复时重建 todo 面板 ──

    @Test
    void lastTodoSnapshotReturnsLatestOfMultipleCalls() {
        AssistantMessage first = AssistantMessage.builder()
                .toolCalls(List.of(new AssistantMessage.ToolCall("c1", "function", "TodoWrite",
                        "{\"todos\":[{\"content\":\"步骤一\",\"activeForm\":\"正在步骤一\",\"status\":\"in_progress\"}]}")))
                .build();
        AssistantMessage second = AssistantMessage.builder()
                .toolCalls(List.of(new AssistantMessage.ToolCall("c2", "function", "TodoWrite",
                        "{\"todos\":[{\"content\":\"步骤一\",\"activeForm\":\"正在步骤一\",\"status\":\"completed\"},"
                        + "{\"content\":\"步骤二\",\"activeForm\":\"正在步骤二\",\"status\":\"in_progress\"}]}")))
                .build();
        List<String> lines = HistoryReplay.lastTodoSnapshot(List.of(first, second));
        assertEquals(List.of("✓ 步骤一", "▶ 步骤二"), lines, "应取最后一次调用，而非第一次");
    }

    @Test
    void lastTodoSnapshotEmptyWhenNoTodoWriteCall() {
        AssistantMessage am = AssistantMessage.builder()
                .toolCalls(List.of(new AssistantMessage.ToolCall("c1", "function", "Grep", "{\"pattern\":\"foo\"}")))
                .build();
        assertTrue(HistoryReplay.lastTodoSnapshot(List.of(am)).isEmpty());
        assertTrue(HistoryReplay.lastTodoSnapshot(null).isEmpty());
        assertTrue(HistoryReplay.lastTodoSnapshot(List.of()).isEmpty());
    }

    @Test
    void lastTodoSnapshotToleratesMalformedArguments() {
        AssistantMessage am = AssistantMessage.builder()
                .toolCalls(List.of(new AssistantMessage.ToolCall("c1", "function", "TodoWrite", "not valid json")))
                .build();
        assertTrue(HistoryReplay.lastTodoSnapshot(List.of(am)).isEmpty(), "格式异常应静默返回空，不抛异常");
    }
}
