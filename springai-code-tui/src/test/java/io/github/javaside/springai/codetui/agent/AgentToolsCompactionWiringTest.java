package io.github.javaside.springai.codetui.agent;

import io.github.javaside.springai.codetui.agent.compaction.NotifyingCompactionStrategy;
import io.github.javaside.springai.codetui.agent.media.FileReference;
import io.github.javaside.springai.codetui.agent.media.MediaReferencePreservingCompactionStrategy;
import io.github.javaside.springai.codetui.agent.media.VisionMaterializer;
import io.github.javaside.springai.codetui.agent.compaction.OfficialCompaction;
import io.github.javaside.springai.codetui.agent.llm.LlmProvider;
import io.github.javaside.springai.codetui.agent.llm.ProviderRegistry;
import io.github.javaside.springai.codetui.agent.compaction.PreflightCompactionAdvisor;
import io.github.javaside.springai.codetui.agent.llm.RequestBudgetChatModel;
import io.github.javaside.springai.codetui.agent.session.FileSessionRepository;
import io.github.javaside.springai.codetui.agent.session.StrictSessionWriteTest.ExpectedLog;
import io.github.javaside.springai.codetui.agent.session.StrictSessionWriteTest;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import reactor.core.publisher.Flux;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import io.github.javaside.springai.codetui.agent.llm.ModelOption;
import java.util.ArrayList;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.compaction.CompactionRequest;
import org.springframework.ai.session.compaction.CompactionResult;
import org.springframework.ai.session.compaction.CompactionStrategy;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import io.github.javaside.springai.codetui.agent.seam.AgentListener;
import io.github.javaside.springai.codetui.agent.seam.AskRequest;

/**
 * 装配级：<b>自动</b>与<b>手动</b>两条压缩路径都必须保住图片引用清单。
 *
 * <p><b>为什么单靠 {@code MediaReferencePreservingCompactionStrategyTest} 不够</b>：那一组测的是装饰器
 * <b>本身</b>，装配上漏了哪条路径它一条都不会红。而漏接恰恰是这里最可能发生的错——自动和手动是两个
 * <b>独立</b>的策略对象（手动那条刻意不包 Notifying，不能顺手复用自动那条），只接自动的话代码照样编译、
 * 自动压缩照样保住图，直到用户按下 {@code /compact} 图才全丢。
 *
 * <p><b>为什么不用反射穿透 delegate 链</b>：断言「链条里含某个类」只认结构，装饰器一换形状（比如将来
 * 改成组合而非嵌套）测试就假红或假绿。这里改为<b>行为断言</b>——给装配方法塞一个假 base，让它吐出
 * 「归档里有一条引用」的结果，然后看走完整条链之后清单在不在。它不关心链条长什么样，只关心那个
 * 缺陷还在不在。代价是装配方法要把 base 作为参数收进来（见 {@link AgentTools#autoCompaction}），
 * 而这正好也让测试不必起一个真 LLM。
 */
class AgentToolsCompactionWiringTest {

    @Test
    void noLegacyStrategy() {
        for (String name : List.of("BoundedSummarizationCompactionStrategy", "CalibrationState",
                "CompleteTokenCountTrigger")) {
            String fqn = OfficialCompaction.class.getPackageName() + "." + name;
            assertThrows(ClassNotFoundException.class, () -> Class.forName(fqn), fqn);
        }
    }

    private static final String ARCHIVED_PATH = ".codetui/artifacts/b7e2f1a0cafebabe.png";

    private record FakeProvider(String id, String defaultModel, ChatModel chatModel) implements LlmProvider {
        @Override public boolean available() { return true; }
        @Override public ChatOptions options(String model) { return ChatOptions.builder().model(model).build(); }
        @Override public List<ModelOption> models() { return List.of(new ModelOption(defaultModel, defaultModel, "")); }
    }

    @Test
    void preflightOnlyAllowsSafeUnchangedRequests(@TempDir Path root) throws Exception {
        var sent = new AtomicInteger();
        var summaries = new AtomicInteger();
        var sessions = DefaultSessionService.builder().sessionRepository(new FileSessionRepository(root)).build();
        sessions.create(CreateSessionRequest.builder().id("s").build());
        sessions.appendEvent(SessionEvent.builder().sessionId("s").message(new UserMessage(" old".repeat(30))).build());
        ChatModel raw = new ChatModel() {
            @Override public ChatResponse call(Prompt p) {
                sent.incrementAndGet();
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
            }
            @Override public Flux<ChatResponse> stream(Prompt p) { return Flux.just(call(p)); }
        };
        var estimator = new JTokkitTokenCountEstimator();
        ChatModel summary = p -> {
            return switch (summaries.incrementAndGet()) {
                case 1, 2 -> throw new IllegalArgumentException("摘要失败");
                case 3 -> throw new CancellationException("取消");
                default -> new ChatResponse(List.of(new Generation(new AssistantMessage("memo"))));
            };
        };
        var strategy = AgentTools.autoCompaction(OfficialCompaction.auto(2, summary, estimator), new RecordingListener());
        var model = RequestBudgetChatModel.wrap(raw, p -> estimator.estimate(p.getContents()), p -> 100);
        var client = ChatClient.builder(model).defaultAdvisors(
                new PreflightCompactionAdvisor(sessions, () -> 1, estimator, strategy),
                SessionMemoryAdvisor.builder(sessions).build()).build();
        java.util.function.Consumer<String> submit = text -> client.prompt().user(text)
                .advisors(a -> a.param(SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY, "s"))
                .stream().content().collectList().block();
        submit.accept("next");
        assertEquals(0, summaries.get());
        assertEquals(1, sent.get());
        submit.accept("short");
        assertEquals(1, summaries.get());
        assertEquals(2, sent.get());
        assertThrows(RequestBudgetChatModel.Rejected.class, () -> submit.accept(" large".repeat(95)));
        assertThrows(CancellationException.class, () -> submit.accept("cancel"));
        StrictSessionWriteTest.blockWrite(root);
        try (var log = new ExpectedLog()) {
            assertThrows(IllegalStateException.class, () -> submit.accept("write"));
            assertEquals(1, log.failures());
        }
        assertEquals(4, summaries.get());
        assertEquals(2, sent.get());
    }

    @Test
    void limitsAfterVisionEvenWithoutCompaction(@TempDir Path root) {
        var sent = new AtomicInteger();
        ChatModel raw = p -> {
            sent.incrementAndGet();
            return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
        };
        var registry = new ProviderRegistry(List.of(new FakeProvider("small", "unknown", raw),
                new FakeProvider("openai", "gpt-5.6-sol", raw)));
        var runtime = AgentTools.build(registry, root, new RecordingListener());
        var small = runtime.visionModels().get("small");
        registry.select("gpt-5.6-sol");
        small.call(new Prompt("ok", ChatOptions.builder().model("unknown").maxTokens(127999).build()));
        var large = new Prompt(" one two three", ChatOptions.builder().model("unknown").maxTokens(127999).build());
        assertThrows(RequestBudgetChatModel.Rejected.class, () -> small.call(large));
        assertEquals(1, sent.get());
        runtime.visionModels().get("openai").call(new Prompt(large.getInstructions(),
                ChatOptions.builder().model("gpt-5.6-sol").maxTokens(127999).build()));
        assertEquals(2, sent.get());
    }

    @Test
    void consecutiveSummariesFollowModelAndRetainToolsAndImage() {
        List<Prompt> prompts = new ArrayList<>();
        LlmProvider provider = new LlmProvider() {
            @Override public String id() { return "fake"; }
            @Override public boolean available() { return true; }
            @Override public ChatModel chatModel() {
                return p -> {
                    prompts.add(p);
                    return new ChatResponse(List.of(new Generation(new AssistantMessage("memo-" + prompts.size()))));
                };
            }
            @Override public ChatOptions options(String id) { return ChatOptions.builder().model(id).maxTokens(100).build(); }
            @Override public List<ModelOption> models() {
                return List.of(new ModelOption("one", "one", ""), new ModelOption("two", "two", ""));
            }
            @Override public String defaultModel() { return "one"; }
        };
        var registry = new ProviderRegistry(List.of(provider));
        var strategy = AgentTools.autoCompaction(OfficialCompaction.auto(2, AgentTools.summaryModel(registry, "sess-1"),
                new JTokkitTokenCountEstimator()), new RecordingListener());
        var sessions = DefaultSessionService.builder().sessionRepository(InMemorySessionRepository.builder().build()).build();
        sessions.create(CreateSessionRequest.builder().id("sess-1").build());
        sessions.appendEvent(archivedWithReference());
        sessions.appendEvent(SessionEvent.builder().sessionId("sess-1").message(AssistantMessage.builder().content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall("x", "function", "Bash", "arg-marker"))).build()).build());
        sessions.appendEvent(SessionEvent.builder().sessionId("sess-1").message(ToolResponseMessage.builder()
                .responses(List.of(new ToolResponseMessage.ToolResponse("x", "Bash", "result-marker"))).build()).build());
        for (String id : List.of("one", "two")) {
            registry.select(id);
            sessions.appendEvent(SessionEvent.builder().sessionId("sess-1").message(new UserMessage(id.repeat(50))).build());
            var result = sessions.compact("sess-1", r -> true, strategy);
            assertTrue(result.coveredEventCount() > 0);
            Prompt prompt = prompts.get(prompts.size() - 1);
            assertEquals(id, prompt.getOptions().getModel());
            assertEquals(8192, prompt.getOptions().getMaxTokens());
            assertTrue(prompt.getInstructions().stream().noneMatch(m -> m instanceof ToolResponseMessage
                    || m instanceof AssistantMessage a && a.hasToolCalls()));
            assertTrue(result.summary().stream().anyMatch(m -> m.getText().contains(ARCHIVED_PATH)),
                    () -> id + result.coveredEvents().stream().map(e -> e.isSynthetic() + ":" + e.getMessage().getText()).toList());
        }
        assertEquals(2, prompts.size());
        assertTrue(prompts.get(0).getContents().contains("arg-marker"));
        assertTrue(prompts.get(0).getContents().contains("result-marker"));
        assertTrue(prompts.get(1).getContents().contains("memo-1"));
    }

    /** 一条被归档、含图片引用的用户事件。 */
    private static SessionEvent archivedWithReference() {
        String block = FileReference.OPEN + "\n"
                + "id: sha256:b7e2f1a0cafebabe\n"
                + "kind: image\n"
                + "mime_type: image/png\n"
                + "size_bytes: 519531\n"
                + "dimensions: 1440x900\n"
                + "name: cart.png\n"
                + "path: " + ARCHIVED_PATH + "\n"
                + "delivery: not_in_view\n"
                + "reason: 更早的回合\n"
                + FileReference.CLOSE;
        return SessionEvent.builder().sessionId("sess-1")
                .message(UserMessage.builder().text("看这张\n" + block).build()).build();
    }

    /** 真实的压缩请求。绝不传 null——见 MediaReferencePreservingCompactionStrategyTest#request 的理由。 */
    private static CompactionRequest request() {
        return CompactionRequest.of(Session.builder().id("sess-1").build(), List.of());
    }

    private static SessionEvent summary() {
        return SessionEvent.builder().sessionId("sess-1")
                .message(UserMessage.builder().text("用户提供了一张截图。").build()).build();
    }

    /** 假的「真正做摘要的策略」：引用块已被改写成自然语言，原块进了 coveredEvents。 */
    private static CompactionStrategy fakeSummariser(SessionEvent summary) {
        // 官方 2.1.0 六参：旧三参 (compacted, archived, tokens) → covered←archived、preserved←compacted（摘要事件
        // 不再以事件形态保留，其消息进 summary）、tokens 透传。
        CompactionResult r = new CompactionResult(List.of(archivedWithReference()), List.of(), List.of(),
                List.of(summary.getMessage()), 9000, "test");
        return req -> r;
    }

    /** 断言压缩结果里确实多了一条带 synthetic 标记、逐字保留了 path 的清单消息。 */
    private static void assertManifestPresent(CompactionResult out, SessionEvent summary, String path) {
        // 官方 2.1.0：清单并入 summary() 尾部（MediaReferencePreserving 主代码），preserved 不动。
        assertEquals(2, out.summary().size(),
                "应在摘要之外多出一条附件清单消息，实际：" + out.summary());
        Message manifest = out.summary().get(1);
        String text = manifest.getText();
        assertTrue(text.startsWith(MediaReferencePreservingCompactionStrategy.MANIFEST_HEADER),
                "末条应是附件清单，实际：" + text);
        assertTrue(text.contains(path), "path 是唯一寻址依据，必须逐字保留，实际：" + text);
        assertTrue(VisionMaterializer.isSynthetic(manifest), "清单消息必须带 synthetic 标记");
        assertEquals(summary.getMessage().getText(), out.summary().get(0).getText(),
                "摘要本身不应被改动");
    }

    @Test
    void autoPath_preservesMediaReferences() {
        SessionEvent summary = summary();
        RecordingListener listener = new RecordingListener();

        CompactionResult out = AgentTools.autoCompaction(fakeSummariser(summary), listener).compact(request());

        assertManifestPresent(out, summary, ARCHIVED_PATH);
        assertEquals("auto", listener.startedReason, "自动路径仍须经 Notifying 上报，reason=auto");
        assertEquals(-1, listener.finishedSaved, "策略返回时尚未持久化");
    }

    @Test
    void manualPath_preservesMediaReferences() {
        SessionEvent summary = summary();

        CompactionResult out = AgentTools.manualCompaction(fakeSummariser(summary)).compact(request());

        assertManifestPresent(out, summary, ARCHIVED_PATH);
    }

    @Test
    void manualPath_doesNotNotify() {
        // 手动路径由 CodingAgent.runCompaction 自行上报；这里若冒出 started，就是同一次压缩被报了两遍。
        //
        // 断言的是<b>类型</b>而不是「某个 listener 没被回调」：manualCompaction 压根不收 listener 参数，
        // 造一个本地 listener 去断言它没被调用，无论实现怎么改都恒真——那种测试拆掉整条防线也不会红。
        // 手动路径一旦被包上 Notifying，最外层类型必然变成 NotifyingCompactionStrategy，这里立刻红。
        CompactionStrategy manual = AgentTools.manualCompaction(fakeSummariser(summary()));
        assertFalse(manual instanceof NotifyingCompactionStrategy,
                "手动策略不该挂 Notifying（会和 CodingAgent.runCompaction 的自报重复），实际：" + manual.getClass());
    }

    /** 只记压缩三事件的最小 listener，其余接缝方法留空。 */
    private static final class RecordingListener implements AgentListener {
        String startedReason;
        int finishedSaved = -1;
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
        @Override public void onCompactionFinished(int eventsRemoved, int tokensSaved) { finishedSaved = tokensSaved; }
        @Override public void onCompactionFailed(String message) { }
    }
}
