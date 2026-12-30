package io.github.javaside.springai.codetui.agent.compaction;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static io.github.javaside.springai.codetui.agent.compaction.PreflightCompactionAdvisorTest.LENGTH;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.compaction.CompactionRequest;
import org.springframework.ai.session.compaction.CompactionResult;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 归档/保留边界必须切在「真正的用户回合起点」(root + USER),绝不落在 tool_use 与其 tool_result 之间。
 *
 * <p>回归:此前边界回退只判 {@link SessionEvent#isRootEvent()},但该方法在 spring-ai-session-management
 * 里只表示「非子 agent 分支」,单 agent 会话恒为 true——回退成空操作,切割点落在工具调用对中间,
 * 保留窗口以孤儿 tool_result 开头,发给 Anthropic 报 400
 * {@code unexpected tool_use_id found in tool_result blocks}(见真实故障会话 20260920T030232)。
 */
class BoundedSummarizationSplitBoundaryTest {

    private static ChatResponse answer(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    @Test
    void autoUsesHalfOfAlreadyReservedBudget() {
        var events = List.of(user("a".repeat(3000)), user("b".repeat(3000)), user("c".repeat(3000)),
                user("d".repeat(3000)));
        var result = OfficialCompaction.auto(14000, p -> answer("summary"), LENGTH).compact(request(events));
        assertEquals(events.subList(0, 2), result.coveredEvents());
        assertEquals(events.subList(2, 4), result.preservedEvents());
    }

    @Test
    void singleOversizedTurnHasNoArchive() {
        var result = OfficialCompaction.auto(1, p -> { throw new AssertionError(); }, LENGTH)
                .compact(request(List.of(user("a".repeat(20000)), assistantCall("x", "Bash"))));
        assertTrue(result.isUnchanged());
    }

    @Test
    void manualTwentySnapsToWholeTurns() {
        List<SessionEvent> events = new ArrayList<>();
        for (int i = 0; i < 9; i++) appendTurn(events, i, 1);
        var result = OfficialCompaction.manual(p -> answer("summary"), LENGTH).compact(request(events));
        // 官方 2.1.1 切点从 index 7 向后对齐到 index 9，保留 18 条而非强凑 20 条。
        assertEquals(events.subList(0, 9), result.coveredEvents());
        assertEquals(events.subList(9, 27), result.preservedEvents());
        assertNoOrphanToolResult(result);
    }

    @Test
    void triggerCountsArgumentsAndResponsesIndependently() {
        var trigger = OfficialCompaction.trigger(100, LENGTH);
        assertFalse(trigger.shouldCompact(request(List.of(assistantCall("x", "Bash"), toolResult("x", "Bash")))));
        String big = "x".repeat(150);
        assertTrue(trigger.shouldCompact(request(List.of(event(AssistantMessage.builder().content("").toolCalls(
                List.of(new AssistantMessage.ToolCall("x", "function", "Bash", big))).build())))));
        assertTrue(trigger.shouldCompact(request(List.of(event(ToolResponseMessage.builder().responses(
                List.of(new ToolResponseMessage.ToolResponse("x", "Bash", big))).build())))));
        assertThrows(ArithmeticException.class, () -> OfficialCompaction.trigger(Long.MAX_VALUE, LENGTH));
        assertThrows(ArithmeticException.class, () -> OfficialCompaction.auto(Long.MAX_VALUE, p -> answer(""), LENGTH));
    }

    @Test
    void failedOrBlankSummaryCannotMoveBoundary() {
        var input = request(List.of(user("a".repeat(20000)), user("b".repeat(20000)), user("end")));
        AtomicInteger calls = new AtomicInteger();
        ChatModel limited = p -> {
            calls.incrementAndGet();
            assertTrue(p.getContents().length() >= 40000);
            throw new IllegalArgumentException("context_length_exceeded");
        };
        assertTrue(OfficialCompaction.auto(2, limited, LENGTH).compact(input).isUnchanged());
        assertEquals(1, calls.get());
        assertTrue(OfficialCompaction.auto(2, p -> answer("  "), LENGTH).compact(input).isUnchanged());
    }

    @Test
    void cancellationStopsCompaction() {
        ChatModel cancelled = p -> { throw new CancellationException(); };
        var strategy = OfficialCompaction.auto(2, cancelled, LENGTH);
        assertThrows(CancellationException.class, () -> strategy.compact(request(List.of(user("old"), user("new")))));
    }

    @Test
    void oversizedLatestTurnIsPreservedAfterOneSummary() {
        var events = List.of(user("first"), user("second"), user("x".repeat(20000)),
                assistantCall("x", "Read"), toolResult("x", "Read"));
        var calls = new AtomicInteger();
        var result = OfficialCompaction.auto(2, prompt -> {
            calls.incrementAndGet();
            assertTrue(prompt.getContents().contains("first"));
            assertTrue(prompt.getContents().contains("second"));
            return answer("summary");
        }, LENGTH).compact(request(events));
        assertEquals(1, calls.get());
        assertEquals(events.subList(0, 2), result.coveredEvents());
        assertEquals(2, result.coveredEventCount());
        assertEquals(events.subList(2, 5), result.preservedEvents());
        assertNoOrphanToolResult(result);
    }

    private static SessionEvent event(Message m) {
        return SessionEvent.builder().sessionId("s").message(m).build();
    }

    private static SessionEvent user(String text) {
        return event(new UserMessage(text));
    }

    private static SessionEvent assistantCall(String id, String tool) {
        return event(AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall(id, "function", tool, "{}")))
                .build());
    }

    private static SessionEvent toolResult(String id, String tool) {
        return event(ToolResponseMessage.builder()
                .responses(List.of(new ToolResponseMessage.ToolResponse(id, tool, "ok")))
                .build());
    }

    /** 一个完整用户回合:USER → (assistant tool_use + tool_result) * steps。 */
    private static void appendTurn(List<SessionEvent> out, int turn, int steps) {
        out.add(user("turn-" + turn));
        for (int s = 0; s < steps; s++) {
            String id = "t" + turn + "s" + s;
            out.add(assistantCall(id, "Bash"));
            out.add(toolResult(id, "Bash"));
        }
    }

    private static CompactionRequest request(List<SessionEvent> events) {
        return CompactionRequest.of(Session.builder().id("s").build(), events);
    }

    /** 保留窗口(摘要 2 条之后)必须以 root USER 事件开头,且不含孤儿 tool_result。 */
    private static void assertNoOrphanToolResult(CompactionResult result) {
        // 官方 2.1.0：preservedEvents 即保留窗口本身（合成摘要分离进 summary()），无需再跳过前导 2 条。
        List<SessionEvent> kept = result.preservedEvents();
        assertFalse(kept.isEmpty(), "应保留最近回合");
        assertEquals(MessageType.USER, kept.get(0).getMessageType(),
                "保留窗口必须从真正的用户回合起点切开,不能以 assistant/tool 中途开头");

        Set<String> seenCallIds = new HashSet<>();
        for (SessionEvent e : kept) {
            Message m = e.getMessage();
            if (m instanceof AssistantMessage am && am.hasToolCalls()) {
                am.getToolCalls().forEach(tc -> seenCallIds.add(tc.id()));
            } else if (m instanceof ToolResponseMessage trm) {
                for (ToolResponseMessage.ToolResponse r : trm.getResponses()) {
                    assertTrue(seenCallIds.contains(r.id()),
                            "保留窗口内的 tool_result(" + r.id() + ")找不到对应的 tool_use → 会触发 Anthropic 400");
                }
            }
        }
    }

    @Test
    void manualCutOnToolResultKeepsWholeTurns() {
        List<SessionEvent> events = new ArrayList<>();
        for (int t = 0; t < 8; t++) appendTurn(events, t, 1);
        events.add(user("end"));
        // 25 - 20 = 5，原始切点恰是第二轮工具结果。
        var result = OfficialCompaction.manual(p -> answer("summary"), LENGTH).compact(request(events));
        assertEquals(events.subList(6, 25), result.preservedEvents());
        assertNoOrphanToolResult(result);
    }
}
