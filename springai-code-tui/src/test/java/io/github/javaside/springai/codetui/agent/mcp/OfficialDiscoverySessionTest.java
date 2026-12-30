package io.github.javaside.springai.codetui.agent.mcp;

import io.github.javaside.springai.codetui.agent.compaction.OfficialCompaction;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import io.github.javaside.springai.codetui.agent.session.FileSessionRepository;
import io.github.javaside.springai.codetui.agent.session.SessionIds;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.SessionService;

import java.nio.file.Path;
import java.util.List;

import static io.github.javaside.springai.codetui.agent.mcp.OfficialDiscoveryTest.*;
import static org.junit.jupiter.api.Assertions.*;

class OfficialDiscoverySessionTest {
    @TempDir Path dir;

    private SessionService reopen() {
        return DefaultSessionService.builder().sessionRepository(new FileSessionRepository(dir)).build();
    }

    private static ToolCall search(String id) {
        return new ToolCall(id, "function", SEARCH, "{\"query\":\"screenshot\"}");
    }

    private static List<String> hits(List<Message> messages) {
        return messages.stream().filter(ToolResponseMessage.class::isInstance).map(ToolResponseMessage.class::cast)
                .flatMap(m -> m.getResponses().stream()).filter(r -> SEARCH.equals(r.name()))
                .map(ToolResponseMessage.ToolResponse::responseData).toList();
    }

    private static void assertPaired(List<Message> messages) {
        var pending = new java.util.HashMap<String, String>();
        for (var message : messages) {
            if (message instanceof org.springframework.ai.chat.messages.AssistantMessage assistant) {
                for (var call : assistant.getToolCalls()) assertNull(pending.put(call.id(), call.name()));
            } else if (message instanceof ToolResponseMessage tool) {
                for (var response : tool.getResponses()) assertEquals(response.name(), pending.remove(response.id()));
            }
        }
        assertTrue(pending.isEmpty(), pending.toString());
    }

    private void verifyStillSearchable(String id, boolean stream) {
        var m = new Script();
        m.ask(new ToolCall("early", "function", TARGET, "{}"));
        m.ask(search("rediscover"));
        m.ask(new ToolCall("late", "function", TARGET, "{}"));
        m.send(m.client(true, new DiscoveryCandidate.Names(), reopen()), stream, id, m.target);
        assertEquals(List.of("Read", SEARCH), m.names(0));
        assertEquals(List.of("Read", SEARCH), m.names(1));
        assertEquals(List.of("Read", TARGET, SEARCH), m.names(2));
        assertEquals(1, m.executions.get());
        assertPaired(reopen().getMessages(id));
    }

    private String seed(boolean stream) {
        var parent = SessionIds.newId();
        var seed = new Script();
        seed.ask(search("first"));
        seed.send(seed.client(true, new DiscoveryCandidate.Names(), reopen()), stream, parent, seed.target);
        var restored = reopen().getMessages(parent);
        assertEquals(List.of("[\"" + TARGET + "\"]"), hits(restored));
        assertPaired(restored);
        return parent;
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void forkKeepsHistoryNotAuthority(boolean stream) {
        String parent = seed(stream);
        var branch = new FileSessionRepository(dir).fork(parent).orElseThrow();
        assertNotEquals(parent, branch);
        verifyStillSearchable(new FileSessionRepository(dir).fork(parent).orElseThrow(), stream);
        var m = new Script();
        m.ask(new ToolCall("guess", "function", TARGET, "{}"));
        m.ask(search("fresh"));
        m.ask(new ToolCall("use", "function", OTHER, "{}"));
        m.send(m.client(true, new DiscoveryCandidate.Names(), reopen()), stream, branch, m.other);
        assertEquals(List.of("[\"" + TARGET + "\"]"), hits(m.prompts.get(0).getInstructions()));
        assertEquals(List.of("Read", SEARCH), m.names(0));
        assertEquals(List.of("Read", OTHER, SEARCH), m.names(2));
        assertEquals(1, m.otherExecutions.get());
        assertEquals(List.of("[\"" + TARGET + "\"]", "[\"" + OTHER + "\"]"), hits(reopen().getMessages(branch)));
        var restored = reopen().getMessages(parent);
        assertEquals(List.of("[\"" + TARGET + "\"]"), hits(restored));
        assertPaired(restored);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void summaryCannotDeclareAStaleTool(boolean stream) {
        String id = seed(stream);
        var service = reopen();
        var filler = new Script();
        var client = filler.client(true, new DiscoveryCandidate.Names(), service);
        for (int i = 0; i < 3; i++) filler.send(client, stream, id, filler.target);
        String marker = "旧工具：" + TARGET;
        var strategy = OfficialCompaction.auto(2, prompt -> new ChatResponse(List.of(
                new Generation(new AssistantMessage(marker)))), new JTokkitTokenCountEstimator());
        var result = service.compact(id, req -> true, strategy);
        assertFalse(result.coveredEvents().isEmpty());
        var resumed = reopen();
        assertTrue(result.coveredEvents().stream().anyMatch(e -> e.hasMessage() && e.getMessage() instanceof ToolResponseMessage));
        // getMessages 是完整历史，模型只接收 EventFilter.active()。两者必须分开验。
        for (var s : List.of(service, resumed)) {
            assertEquals(List.of("[\"" + TARGET + "\"]"), hits(s.getMessages(id)));
            var active = s.getEvents(id, org.springframework.ai.session.EventFilter.active()).stream()
                    .map(org.springframework.ai.session.SessionEvent::getMessage).toList();
            assertTrue(hits(active).isEmpty());
            assertTrue(active.stream().anyMatch(msg -> marker.equals(msg.getText())));
        }
        verifyStillSearchable(new FileSessionRepository(dir).fork(id).orElseThrow(), stream);
        var m = new Script();
        m.ask(search("afterCompact"));
        m.ask(new ToolCall("execute", "function", OTHER, "{}"));
        m.send(m.client(true, new DiscoveryCandidate.Names(), resumed), stream, id, m.other);
        assertTrue(hits(m.prompts.get(0).getInstructions()).isEmpty());
        assertTrue(m.prompts.get(0).getInstructions().stream().anyMatch(msg -> marker.equals(msg.getText())));
        assertEquals(List.of("Read", SEARCH), m.names(0));
        assertEquals(List.of("Read", OTHER, SEARCH), m.names(1));
        assertEquals(1, m.otherExecutions.get());
    }
}
