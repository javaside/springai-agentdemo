package io.github.javaside.springai.codetui.agent.compaction;

import io.github.javaside.springai.codetui.agent.seam.AgentListener;
import io.github.javaside.springai.codetui.agent.seam.AskRequest;
import org.junit.jupiter.api.Test;
import org.springframework.ai.session.compaction.CompactionRequest;
import org.springframework.ai.session.compaction.CompactionResult;
import org.springframework.ai.session.compaction.CompactionStrategy;

import io.github.javaside.springai.codetui.agent.session.FileSessionRepository;
import io.github.javaside.springai.codetui.agent.session.StrictSessionWriteTest;
import io.github.javaside.springai.codetui.agent.session.StrictSessionWriteTest.ExpectedLog;
import org.springframework.ai.session.*;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import java.nio.file.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 策略不提前报成功；预检入口等仓库提交后再报，失败时不重复通知。 */
class NotifyingCompactionStrategyTest {

    /** 只记录压缩三事件的最小 listener，其余接缝方法留空。 */
    private static final class CapturingListener implements AgentListener {
        final AtomicInteger successes = new AtomicInteger();
        String startedReason;
        int finishedRemoved = -1, finishedSaved = -1;
        String failedMessage;
        @Override public void onTurnStarted(long turnId) { }
        @Override public void onUserMessage(long turnId, String text) { }
        @Override public void onAssistantToken(long turnId, String token) { }
        @Override public void onToolStarted(long turnId, String toolName, String input) { }
        @Override public void onToolFinished(long turnId, String toolName, String output, boolean ok) { }
        @Override public void onSubagentStarted(long turnId, String taskId, String agentName, String description) { }
        @Override public void onSubagentFinished(long turnId, String taskId, String finalText) { }
        @Override public void onTodoUpdated(long turnId, List<String> todoLines) { }
        @Override public void onTurnComplete(long turnId) { }
        @Override public void onError(long turnId, Throwable error) { }
        @Override public void onQuestionAsked(long turnId, AskRequest request) { }
        @Override public void onCompactionStarted(String reason) { startedReason = reason; }
        @Override public void onCompactionFinished(int eventsRemoved, int tokensSaved) {
            successes.incrementAndGet();
            finishedRemoved = eventsRemoved; finishedSaved = tokensSaved;
        }
        @Override public void onCompactionFailed(String message) { failedMessage = message; }
    }

    @Test
    void failedWriteNeverNotifiesSuccess(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        var repo = new FileSessionRepository(dir);
        var sessions = DefaultSessionService.builder().sessionRepository(repo).build();
        sessions.create(CreateSessionRequest.builder().id("s").build());
        for (String text : List.of("old", "new")) {
            sessions.appendEvent(SessionEvent.builder().sessionId("s").message(new UserMessage(text)).build());
        }
        var listener = new CapturingListener();
        var successes = listener.successes;
        var main = new AtomicInteger();
        ChatModel model = new ChatModel() {
            @Override public ChatResponse call(Prompt prompt) { throw new AssertionError(); }
            @Override public Flux<ChatResponse> stream(Prompt prompt) { main.incrementAndGet(); return Flux.empty(); }
        };
        var mode = new AtomicReference<>("blank");
        ChatModel summary = p -> {
            if (mode.get().equals("cancel")) throw new CancellationException("取消");
            if (mode.get().equals("error")) throw new IllegalArgumentException("timeout");
            return new ChatResponse(List.of(new Generation(new AssistantMessage(mode.get().equals("blank") ? " " : "memo"))));
        };
        var length = PreflightCompactionAdvisorTest.LENGTH;
        var strategy = new NotifyingCompactionStrategy(OfficialCompaction.auto(2, summary, length), listener, "auto");
        var advisor = new PreflightCompactionAdvisor(sessions, () -> 1, length, strategy);
        var client = ChatClient.builder(model).defaultAdvisors(advisor).build();
        Runnable run = () -> client.prompt().user("next").advisors(a -> a.param(SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY, "s"))
                .stream().content().collectList().block();
        run.run();
        assertEquals(0, successes.get());
        assertTrue(listener.failedMessage.contains("空摘要"));
        mode.set("error");
        run.run();
        assertTrue(listener.failedMessage.contains("摘要失败"));
        mode.set("cancel");
        assertThrows(CancellationException.class, run::run);
        assertEquals(0, successes.get());
        mode.set("ok");
        StrictSessionWriteTest.blockWrite(dir);
        try (var log = new ExpectedLog()) {
            assertThrows(IllegalStateException.class, run::run);
            assertEquals(1, log.failures());
        }
        assertEquals(0, successes.get());
        assertEquals(2, main.get());
        assertEquals(2, repo.getEventVersion("s"));
        assertTrue(listener.failedMessage.contains("持久化"));
        StrictSessionWriteTest.restore(dir);
        run.run();
        assertEquals(1, successes.get());
        assertEquals(1, listener.finishedRemoved);
        assertEquals(3, new FileSessionRepository(dir).getEventVersion("s"));
    }

    @Test
    void strategyAloneOnlyStarts() {
        CapturingListener listener = new CapturingListener();
        // archivedEvents 为空 → coveredEventCount()==0；tokensEstimatedSaved==1234。
        // 官方 2.1.0 六参：旧三参 (compacted, archived, tokens) → covered←archived（空）、preserved←compacted（空）、summary 空。
        CompactionResult result = new CompactionResult(List.of(), List.of(), List.of(), List.of(), 1234, "test");
        AtomicReference<CompactionRequest> seen = new AtomicReference<>();
        CompactionStrategy spyDelegate = req -> { seen.set(req); return result; };

        var notifying = new NotifyingCompactionStrategy(spyDelegate, listener, "manual");
        CompactionResult out = notifying.compact(null);   // spyDelegate 忽略入参，可传 null

        assertEquals(result, out, "应透传 delegate 的结果");
        assertEquals("manual", listener.startedReason);
        assertEquals(0, listener.successes.get());
        assertNull(listener.failedMessage, "成功路径不应发 failed（与 finished 互斥）");
    }

    @Test
    void failure_firesStartedThenFailed_andRethrows() {
        CapturingListener listener = new CapturingListener();
        CompactionStrategy delegate = req -> { throw new RuntimeException("boom"); };

        var notifying = new NotifyingCompactionStrategy(delegate, listener, "auto");

        RuntimeException ex = assertThrows(RuntimeException.class, () -> notifying.compact(null));
        assertEquals("boom", ex.getMessage(), "异常应重抛");
        assertEquals("auto", listener.startedReason, "失败前应已发 started");
        assertTrue(listener.failedMessage.contains("boom"), "应发 failed 且含原因");
        assertEquals(-1, listener.finishedRemoved, "失败路径不应发 finished（与 failed 互斥）");
    }
}
