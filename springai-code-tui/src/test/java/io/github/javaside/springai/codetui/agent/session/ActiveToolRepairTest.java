package io.github.javaside.springai.codetui.agent.session;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventQuery;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.compaction.TokenCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ActiveToolRepairTest {
    @TempDir Path dir;

    private static SessionEvent event(Message message) {
        return SessionEvent.builder().sessionId("s").message(message).build();
    }

    private static SessionEvent call(String... ids) {
        return event(AssistantMessage.builder().content("").toolCalls(Arrays.stream(ids)
                .map(id -> new AssistantMessage.ToolCall(id, "function", "Bash", "{}")).toList()).build());
    }

    private static SessionEvent result(String... ids) {
        return event(ToolResponseMessage.builder().responses(Arrays.stream(ids)
                .map(id -> new ToolResponseMessage.ToolResponse(id, "Bash", "done")).toList()).build());
    }

    private static SessionEvent boundary(int count, String... preserved) {
        return SessionEvent.builder().sessionId("s").type(EventType.COMPACTION)
                .payload("coveredEventCount", count).payload("pinnedEventIds", List.of())
                .payload("preservedEventIds", List.of(preserved)).build();
    }

    private FileSessionRepository seed(SessionEvent... events) {
        var repo = new FileSessionRepository(dir);
        repo.save(Session.builder().id("s").build());
        repo.replaceEvents("s", List.of(events));
        return repo;
    }

    private static List<String> order(List<SessionEvent> events) {
        List<String> ids = new ArrayList<>();
        for (var e : events) {
            if (!e.hasMessage()) continue;
            if (e.getMessage() instanceof AssistantMessage a) a.getToolCalls().forEach(c -> ids.add("call:" + c.id()));
            if (e.getMessage() instanceof ToolResponseMessage t) t.getResponses().forEach(r -> ids.add("result:" + r.id()));
        }
        return ids;
    }

    @Test
    void repairsBeforeNextCompaction() {
        var call = call("x");
        var result = result("x");
        var repo = seed(event(new UserMessage("archived")), call, boundary(2),
                event(new UserMessage("旧摘要提示")), event(new AssistantMessage("旧摘要正文")), result,
                event(new UserMessage("下一轮")));
        var original = repo.findEvents("s", EventFilter.all());
        long version = repo.getEventVersion("s");
        var active = repo.findEvents("s", EventFilter.active());
        assertEquals(List.of("call:x", "result:x"), order(active));
        assertSame(call, active.get(2));
        assertEquals(List.of(call), repo.findEvents("s", EventFilter.active().toBuilder()
                .messageTypes(Set.of(MessageType.ASSISTANT)).lastN(1).build()));
        // 官方 lastN 从结果向前回溯到轮首；从 USER 开始才精确截断。
        assertEquals(active, repo.findEvents("s", EventFilter.active().toBuilder().lastN(2).build()));
        assertEquals(List.of(original.get(6)), repo.findEvents("s", EventFilter.active().toBuilder().lastN(1).build()));
        var service = DefaultSessionService.builder().sessionRepository(repo).build();
        assertEquals(List.of(original.get(0)), service.searchEvents("s", EventQuery.keyword("archived")));
        assertEquals(original, repo.findEvents("s", EventFilter.all()));
        assertEquals(version, repo.getEventVersion("s"));

        var trigger = TokenCountTrigger.builder().threshold(1).build();
        var strategy = WindowCompactionStrategy.builder().lastEvents(1)
                .summarizer(r -> List.of(new AssistantMessage("新摘要"))).build();
        assertFalse(service.compact("s", r -> {
            assertEquals(active, r.events());
            return trigger.shouldCompact(r);
        }, r -> {
            assertEquals(active, r.events());
            return strategy.compact(r);
        }).isUnchanged());
        var reopened = new FileSessionRepository(dir);
        assertEquals(List.of("新摘要", "下一轮"), reopened.findEvents("s", EventFilter.active()).stream()
                .map(e -> e.getMessage().getText()).toList());
        assertEquals(List.of("call:x", "result:x"), order(reopened.findEvents("s", EventFilter.all())));
    }

    @Test
    void keepsOriginalIdsAcrossOfficialWriteAndRestart() {
        var call = call("x", "y");
        var result = result("y", "x");
        var repo = seed(call, boundary(1), event(new UserMessage("旧轮")), event(new UserMessage("保留轮")), result);
        var service = DefaultSessionService.builder().sessionRepository(repo).build();
        var strategy = WindowCompactionStrategy.builder().lastEvents(2)
                .summarizer(r -> List.of(new AssistantMessage("摘要"))).build();
        assertFalse(service.compact("s", r -> true, strategy).isUnchanged());
        var reopened = new FileSessionRepository(dir);
        var raw = EventFilter.active().apply(reopened.findEvents("s", EventFilter.all()));
        assertEquals(List.of(call.getId(), result.getId()), raw.stream().skip(2).map(SessionEvent::getId).toList());
        assertEquals(raw, reopened.findEvents("s", EventFilter.active()));
    }

    @Test
    void refusesAmbiguousOrIncompleteGroupsBeforeTriggerOrMemoryLoad() {
        for (var repo : List.of(seed(call("x"), call("x"), boundary(2), result("x")),
                seed(call("x", "y"), boundary(1), result("x")), seed(call("x"), boundary(1), result("x", "x")),
                seed(call("x"), event(new UserMessage("另一轮")), boundary(2), result("x")),
                seed(call("x"), boundary(1), event(ToolResponseMessage.builder().responses(List.of(
                        new ToolResponseMessage.ToolResponse("x", "Other", "done"))).build())))) {
            var service = DefaultSessionService.builder().sessionRepository(repo).build();
            long version = repo.getEventVersion("s");
            assertThrows(IllegalStateException.class, () -> service.compact("s", r -> fail("不应触发"), r -> fail()));
            assertThrows(IllegalStateException.class, () -> service.compact("s", r -> true, r -> fail("不应归档")));
            assertTrue(assertThrows(IllegalStateException.class, () -> service.getActiveMessages("s"))
                    .getMessage().contains("新会话"));
            assertEquals(version, repo.getEventVersion("s"));
        }
    }
}
