package io.github.javaside.springai.codetui.agent.compaction;

import io.github.javaside.springai.codetui.agent.session.FileSessionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.content.MediaContent;
import org.springframework.ai.tokenizer.TokenCountEstimator;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.ai.session.compaction.CompactionResult;
import org.springframework.ai.session.compaction.CompactionStrategy;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PreflightCompactionAdvisorTest {

    static final TokenCountEstimator LENGTH = new TokenCountEstimator() {
        @Override public int estimate(String text) { return text.length(); }
        @Override public int estimate(MediaContent c) { return estimate(c.getText()); }
        @Override public int estimate(Iterable<MediaContent> contents) {
            int total = 0;
            for (MediaContent c : contents) total += estimate(c);
            return total;
        }
    };

    private static SessionService open(Path dir) {
        return DefaultSessionService.builder().sessionRepository(new FileSessionRepository(dir)).build();
    }

    private static SessionEvent event(Message message) {
        return SessionEvent.builder().sessionId("s").message(message).build();
    }

    private static List<String> order(List<Message> messages) {
        List<String> ids = new ArrayList<>();
        for (Message m : messages) {
            if (m instanceof AssistantMessage a) a.getToolCalls().forEach(c -> ids.add("call:" + c.id()));
            if (m instanceof ToolResponseMessage t) t.getResponses().forEach(r -> ids.add("result:" + r.id()));
        }
        return ids;
    }

    @Test
    void keepsPendingBashAcrossPreflight(@TempDir Path dir) {
        verifyPending(dir, List.of("x"), List.of("call:x", "result:x"));
    }

    @Test
    void keepsParallelCallsAcrossPreflight(@TempDir Path dir) {
        verifyPending(dir, List.of("x", "y"), List.of("call:x", "call:y", "result:x", "result:y"));
    }

    private void verifyPending(Path dir, List<String> ids, List<String> expected) {
        SessionService sessions = open(dir);
        sessions.create(CreateSessionRequest.builder().id("s").build());
        sessions.appendEvent(event(new UserMessage("old")));
        sessions.appendEvent(event(new AssistantMessage("done")));
        sessions.appendEvent(event(new UserMessage("large".repeat(5000))));
        SessionEvent call = event(AssistantMessage.builder().content("").toolCalls(ids.stream()
                .map(id -> new AssistantMessage.ToolCall(id, "function", "Bash", "{}" )).toList()).build());
        sessions.appendEvent(call);
        ChatModel summary = p -> new ChatResponse(List.of(new Generation(new AssistantMessage("summary"))));
        CompactionResult result = sessions.compact("s", OfficialCompaction.trigger(400, LENGTH),
                OfficialCompaction.auto(8000, summary, LENGTH));
        sessions.appendEvent(event(ToolResponseMessage.builder().responses(ids.stream()
                .map(id -> new ToolResponseMessage.ToolResponse(id, "Bash", "ok")).toList()).build()));
        SessionService reloaded = open(dir);
        List<SessionEvent> active = reloaded.getEvents("s", EventFilter.active());
        List<String> toolOrder = order(active.stream().map(SessionEvent::getMessage).toList());
        AtomicReference<List<String>> received = new AtomicReference<>();
        ChatModel model = prompt -> {
            received.set(order(prompt.getInstructions()));
            return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
        };
        ChatClient.builder(model).defaultAdvisors(SessionMemoryAdvisor.builder(reloaded).build()).build()
                .prompt().user("next").advisors(a -> a.param(SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY, "s"))
                .call().content();
        org.junit.jupiter.api.Assertions.assertAll(
                () -> assertTrue(result.preservedEvents().contains(call)),
                () -> assertTrue(result.coveredEventCount() > 0),
                () -> assertTrue(active.stream().anyMatch(e -> e.getId().equals(call.getId()))),
                () -> assertEquals(expected, toolOrder),
                () -> assertEquals(expected, received.get()));
    }

    @Test
    void compactsPersistedHistoryBeforeModelReceivesNextRequest() {
        SessionService sessions = DefaultSessionService.builder()
                .sessionRepository(InMemorySessionRepository.builder().build()).build();
        sessions.create(CreateSessionRequest.builder().id("s").build());
        for (int i = 0; i < 8; i++) {
            sessions.appendEvent(SessionEvent.builder().sessionId("s")
                    .message(new UserMessage("x".repeat(100))).build());
        }
        ArrayList<Integer> modelPromptSizes = new ArrayList<>();
        ChatModel model = new ChatModel() {
            @Override public ChatResponse call(Prompt prompt) { return answer(prompt); }
            @Override public Flux<ChatResponse> stream(Prompt prompt) { return Flux.just(answer(prompt)); }
            private ChatResponse answer(Prompt prompt) {
                modelPromptSizes.add(prompt.getInstructions().stream()
                        .mapToInt(m -> m.getText() == null ? 0 : m.getText().length()).sum());
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
            }
        };
        CompactionStrategy deterministic = request -> {
            // 官方 2.1.0 六参：旧三参 (compacted, archived, tokens) → covered←archived、preserved←保留尾部
            // （旧 compacted 除合成摘要外的部分）、summary←合成摘要消息、tokens 透传。
            List<SessionEvent> archived = List.copyOf(request.events().subList(0, 6));
            List<SessionEvent> kept = List.copyOf(request.events().subList(6, request.events().size()));
            return new CompactionResult(archived, List.of(), kept,
                    List.of(new AssistantMessage("summary")), 500, "test");
        };
        var threshold = new java.util.concurrent.atomic.AtomicLong(10_000);
        ChatClient client = ChatClient.builder(model)
                .defaultAdvisors(
                        new PreflightCompactionAdvisor(sessions, threshold::get, LENGTH, deterministic),
                        SessionMemoryAdvisor.builder(sessions).build())   // 官方 2.1.0 Builder 无 defaultUserId
                .build();

        threshold.set(400); // 装配后切换到小窗口，不能沿用构造时的阈值。
        client.prompt().user("new").advisors(a -> a.param(
                SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY, "s"))
                .stream().content().collectList().block();

        // 官方 2.1.0 append-only：被压缩覆盖的事件仍在日志里（全量 11 条），活跃视图才是发给模型的历史。
        assertEquals(5, sessions.getEvents("s", org.springframework.ai.session.EventFilter.active()).size(),
                "模型调用前活跃视图应为 summary + 最近两条，再追加本轮 user/assistant");
        assertTrue(modelPromptSizes.get(0) < 400,
                "模型第一次收到的就必须是压缩后历史，而不是先发送超限历史再 after 压缩");
    }
}
