package io.github.javaside.springai.codetui.agent;

import io.github.javaside.springai.codetui.agent.interjection.Interjections;
import io.github.javaside.springai.codetui.agent.llm.RequestBudgetChatModel;
import io.github.javaside.springai.codetui.agent.llm.StreamRetryConfig;
import io.github.javaside.springai.codetui.agent.session.FileSessionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.session.SessionEvent;
import reactor.core.publisher.Flux;

import io.github.javaside.springai.codetui.agent.compaction.OfficialCompaction;
import io.github.javaside.springai.codetui.agent.compaction.PreflightCompactionAdvisor;
import io.github.javaside.springai.codetui.agent.session.StrictSessionWriteTest;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

import static io.github.javaside.springai.codetui.agent.CodingAgentTurnResumeTest.*;
import static org.junit.jupiter.api.Assertions.*;

class RejectedInputTest {
    @TempDir Path root;

    static CodingAgent submit(FileSessionRepository repo, ChatModel model, RecordingListener listener, String text)
            throws InterruptedException {
        var service = sessions(repo);
        var queue = new Interjections();
        var agent = agent(service, repo, client(model, service, queue), listener, "s", new AtomicLong(), queue,
                null, new StreamRetryConfig(StreamRetryConfig.StreamRetryMode.ALL), null);
        agent.submit(text);
        awaitTurnEnd(listener);
        return agent;
    }

    static Flux<ChatResponse> overflow() {
        return Flux.error(response(400));
    }

    private static WebClientResponseException response(int status) {
        return WebClientResponseException.create(status, "error", null,
                "{\"error\":{\"code\":\"context_length_exceeded\"}}".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    }

    @Test void overflowWordsAreNotProofOfRejection() throws Exception {
        for (var failure : List.of(new IllegalArgumentException("context_length_exceeded"), response(503), response(429))) {
            var repo = new FileSessionRepository(root.resolve(failure.getClass().getSimpleName()));
            var listener = new RecordingListener();
            var agent = submit(repo, stubModel(new CopyOnWriteArrayList<>(), script(() -> Flux.error(failure))), listener, "保留");
            assertNull(agent.takeRejectedDraft());
            assertEquals(List.of("保留"), sessionTexts(sessions(repo), "s"));
        }
    }

    @Test void echoedOverflowIsNotARejection() throws Exception {
        var repo = new FileSessionRepository(root);
        var echo = WebClientResponseException.create(400, "error", null,
                "{\"error\":{\"message\":\"invalid field: context_length_exceeded\"}}".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        var agent = submit(repo, stubModel(new CopyOnWriteArrayList<>(), script(() -> Flux.error(echo))),
                new RecordingListener(), "保留");
        assertNull(agent.takeRejectedDraft());
        assertEquals(List.of("保留"), sessionTexts(sessions(new FileSessionRepository(root)), "s"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"preflight", "append", "reject", "conflict"})
    void preflightSurvivesRejectionOrFailedAppend(String stage) throws Exception {
            boolean failWrite = !stage.equals("reject");
            var dir = root.resolve(stage);
            var repo = new FileSessionRepository(dir);
            var service = sessions(repo);
            service.create(CreateSessionRequest.builder().id("s").build());
            var pending = SessionEvent.builder().sessionId("s").message(new UserMessage("待发")).build();
            service.appendEvent(SessionEvent.builder().sessionId("s").message(new UserMessage("old ".repeat(12000))).build());
            service.appendEvent(SessionEvent.builder().sessionId("s").message(new AssistantMessage("done")).build());
            service.appendEvent(SessionEvent.builder().sessionId("s").message(new UserMessage("recent")).build());
            service.appendEvent(SessionEvent.builder().sessionId("s").message(new AssistantMessage("ok")).build());
            service.appendEvent(pending);
            var tokens = new JTokkitTokenCountEstimator();
            var pre = new PreflightCompactionAdvisor(service, () -> {
                if (stage.equals("preflight")) StrictSessionWriteTest.blockWrite(dir);
                return 400;
            }, tokens,
                    OfficialCompaction.auto(8000, p -> chunk("历史摘要"), tokens));
            var queue = new Interjections();
            var listener = new RecordingListener();
            var prompts = new CopyOnWriteArrayList<Prompt>();
            var chat = client(stubModel(prompts, script(RejectedInputTest::overflow)), service, queue).mutate()
                    .defaultAdvisors(pre, new PreflightCompactionAdvisor(service, () -> {
                        // 第二道检查在预压缩提交之后、记忆追加之前制造持续写故障。
                        if (stage.equals("append")) StrictSessionWriteTest.blockWrite(dir);
                        if (stage.equals("conflict")) service.appendMessage("s", new UserMessage("并发"));
                        return Integer.MAX_VALUE;
                    }, tokens, input -> { throw new AssertionError(); })).build();
            var agent = agent(service, repo, chat, listener, "s", new AtomicLong(), queue,
                    null, new StreamRetryConfig(StreamRetryConfig.StreamRetryMode.ALL), null);
            try (var log = new StrictSessionWriteTest.ExpectedLog()) {
                agent.submit("正文");
                awaitTurnEnd(listener);
                assertEquals(stage.equals("append") || stage.equals("preflight") ? 1 : 0, log.failures());
            }
            if (stage.equals("append") || stage.equals("preflight")) StrictSessionWriteTest.restore(dir);
            var reopened = sessions(new FileSessionRepository(dir));
            var events = reopened.getEvents("s");
            assertEquals(1, events.stream().filter(e -> pending.getId().equals(e.getId())).count(), stage);
            assertEquals(!stage.equals("preflight"), reopened.getActiveMessages("s").stream().anyMatch(m -> m.getText().contains("历史摘要")));
            assertEquals(stage.equals("conflict") ? "并发" : "待发", events.get(events.size() - 1).getMessage().getText());
            assertEquals(failWrite ? 0 : 1, prompts.size());
            assertEquals("正文", agent.takeRejectedDraft());
            assertTrue(agent.pendingInterjectionTexts().isEmpty());
            if (!failWrite) {
                assertEquals("待发\n\n正文", lastMsg(prompts.get(0)).getText());
                assertEquals(1, prompts.get(0).getInstructions().stream().filter(m -> m.getText().contains("待发")).count());
            }
    }

    @Test void shortInputAfterRejection() throws Exception {
        for (boolean local : List.of(false, true)) {
            var dir = root.resolve("session-" + local);
            var prompts = new CopyOnWriteArrayList<Prompt>();
            ChatModel model = stubModel(prompts, script(RejectedInputTest::overflow));
            var listener = new RecordingListener();
            submit(new FileSessionRepository(dir), local ? RequestBudgetChatModel.wrap(model, p -> 101, p -> 100) : model,
                    listener, "长消息");
            assertEquals(1, listener.errors.size());
            assertEquals(local ? 0 : 1, prompts.size());
            prompts.clear();
            submit(new FileSessionRepository(dir), stubModel(prompts, script(() -> Flux.just(chunk("好")))),
                    new RecordingListener(), "短消息");
            String nextText = lastMsg(prompts.get(0)).getText();
            assertEquals("短消息", nextText);
        }
    }

    @Test void concurrentWriteSurvives() throws Exception {
        for (boolean local : List.of(false, true)) {
            var repo = new FileSessionRepository(root.resolve("conflict-" + local));
            Runnable append = () -> repo.appendEvent(SessionEvent.builder().sessionId("s").message(new UserMessage("并发")).build());
            ChatModel model = stubModel(new CopyOnWriteArrayList<>(), script(() -> { append.run(); return overflow(); }));
            var listener = new RecordingListener();
            submit(repo, local ? RequestBudgetChatModel.wrap(model, p -> { append.run(); return 101; }, p -> 100) : model,
                    listener, "长消息");
            assertEquals(List.of("长消息", "并发"), sessionTexts(sessions(repo), "s"));
            assertTrue(listener.errors.get(0)[1].toString().contains("新会话"));
        }
    }

    @Test void draftAndInFlightStaySeparate() throws Exception {
        var repo = new FileSessionRepository(root);
        var listener = new RecordingListener();
        var service = sessions(repo);
        var queue = new Interjections();
        var prompts = new CopyOnWriteArrayList<Prompt>();
        var model = stubModel(prompts, script(() -> {
            queue.offer("插话一");
            queue.offer("插话二");
            return overflow();
        }));
        var agent = agent(service, repo, client(model, service, queue), listener, "s", new AtomicLong(), queue,
                null, new StreamRetryConfig(StreamRetryConfig.StreamRetryMode.ALL), null);
        agent.submit("正文");
        awaitTurnEnd(listener);
        var view = new io.github.javaside.springai.codetui.ui.CodeTuiView(
                new io.github.javaside.springai.codetui.ui.ConversationState(), agent, root);
        var tick = view.getClass().getDeclaredMethod("tickForTest");
        var input = view.getClass().getDeclaredMethod("inputTextForTest");
        tick.setAccessible(true);
        input.setAccessible(true);
        tick.invoke(view);
        tick.invoke(view);
        assertEquals("正文", input.invoke(view));
        assertEquals(List.of("插话一", "插话二"), agent.pendingInterjectionTexts());
        assertTrue(agent.takePendingInterjections().isEmpty());
        assertEquals("插话二", agent.takeBackLastInterjection().orElseThrow());
        assertEquals("插话一", agent.takeBackLastInterjection().orElseThrow());
        assertTrue(agent.takeBackLastInterjection().isEmpty());
        assertEquals(1, prompts.size());
    }

    @Test void toolFollowUpKeepsCompleteGroup() throws Exception {
        var repo = new FileSessionRepository(root);
        var service = sessions(repo);
        var queue = new Interjections();
        var listener = new RecordingListener();
        var prompts = new CopyOnWriteArrayList<Prompt>();
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var model = stubModel(prompts, script(() -> Flux.just(toolCallChunk(1)), RejectedInputTest::overflow));
        var agent = agent(service, repo, client(model, service, queue, quickTool(calls)), listener, "s",
                new AtomicLong(), queue, null, new StreamRetryConfig(StreamRetryConfig.StreamRetryMode.ALL), null);
        agent.submit("原文");
        awaitTurnEnd(listener);
        assertEquals(2, prompts.size());
        assertEquals(1, calls.get());
        assertTrue(listener.errors.get(0)[1].toString().contains("整理上下文"));
        assertNull(agent.takeRejectedDraft());
        assertEquals(List.of("user[原文]", "assistant(tool_calls)", "tool[工具结果]"), describeKinds(service, "s"));
    }

    @Test void sameIdChangedVersionDoesNotWithdraw() throws Exception {
        var repo = new FileSessionRepository(root);
        var listener = new RecordingListener();
        submit(repo, stubModel(new CopyOnWriteArrayList<>(), script(() -> {
            repo.replaceEvents("s", sessions(repo).getEvents("s"));
            return overflow();
        })), listener, "原文");
        assertEquals(List.of("原文"), sessionTexts(sessions(repo), "s"));
        assertTrue(listener.errors.get(0)[1].toString().contains("恢复时被合并"));
    }

    @Test void partialOrNetworkFailureKeepsUser() throws Exception {
        for (boolean partial : List.of(false, true)) {
            var repo = new FileSessionRepository(root.resolve("keep-" + partial));
            var listener = new RecordingListener();
            submit(repo, stubModel(new CopyOnWriteArrayList<>(), script(() -> partial
                    ? Flux.concat(Flux.just(chunk("已输出")), overflow()) : Flux.error(new RuntimeException("网络中断")))), listener, "保留");
            assertEquals(1, listener.errors.size());
            if (partial) assertInstanceOf(WebClientResponseException.class, listener.errors.get(0)[1]);
            assertEquals(List.of("保留"), sessionTexts(sessions(repo), "s"));
        }
    }
}
