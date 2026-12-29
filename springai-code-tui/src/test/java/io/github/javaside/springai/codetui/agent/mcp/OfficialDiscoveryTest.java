package io.github.javaside.springai.codetui.agent.mcp;

import io.github.javaside.springai.codetui.agent.tools.TurnToolLimitWiring;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.MemoryAdvisor;
import org.springframework.ai.chat.client.advisor.toolsearch.ToolSearchToolCallingAdvisor;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.*;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.toolsearch.index.lucene.LuceneToolIndex;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** 脚本只替代模型，不替代索引、记忆、调度或工具执行。 */
class OfficialDiscoveryTest {
    static final String SEARCH = "toolSearchTool";
    static final String TARGET = "mcp__demo__take_screenshot";
    static final String OTHER = "mcp__other__take_screenshot";
    private static final AssistantMessage.ToolCall FIND = new AssistantMessage.ToolCall(
            "find", "function", SEARCH, "{\"query\":\"screenshot\"}");

    static class Script implements ChatModel {
        final List<Prompt> prompts = new ArrayList<>();
        final List<Boolean> historyAtSelection = new ArrayList<>();
        final Queue<AssistantMessage> answers = new ArrayDeque<>();
        final AtomicInteger executions = new AtomicInteger();
        final AtomicInteger reads = new AtomicInteger();
        final ToolCallback read = ToolSearchLoopTest.target("Read", reads);
        final ToolCallback target = ToolSearchLoopTest.target(TARGET, executions);
        final AtomicInteger otherExecutions = new AtomicInteger();
        final ToolCallback other = ToolSearchLoopTest.target(OTHER, otherExecutions);

        void ask(AssistantMessage.ToolCall... calls) {
            answers.add(AssistantMessage.builder().content("").toolCalls(List.of(calls)).build());
        }
        public ChatOptions getOptions() { return ToolCallingChatOptions.builder().build(); }
        public Flux<ChatResponse> stream(Prompt prompt) { return Flux.just(call(prompt)); }
        public ChatResponse call(Prompt prompt) {
            prompts.add(prompt);
            var answer = answers.isEmpty() ? new AssistantMessage("ok") : answers.remove();
            return new ChatResponse(List.of(new Generation(answer)));
        }
        List<String> names(int n) {
            return ((ToolCallingChatOptions) prompts.get(n).getOptions()).getToolCallbacks().stream()
                    .map(t -> t.getToolDefinition().name()).sorted().toList();
        }
        ChatClient client(boolean candidate, boolean normalize) {
            return client(candidate, normalize ? new DiscoveryCandidate.Names() : new LuceneToolIndex());
        }
        ChatClient client(boolean candidate, org.springframework.ai.tool.toolsearch.ToolIndex index) {
            var sessions = DefaultSessionService.builder().sessionRepository(InMemorySessionRepository.builder().build()).build();
            return client(candidate, index, sessions);
        }
        ChatClient client(boolean candidate, org.springframework.ai.tool.toolsearch.ToolIndex index,
                          org.springframework.ai.session.SessionService sessions) {
            ToolCallingAdvisor.Builder<?> builder = candidate ? new DiscoveryCandidate.Factory(read, index, historyAtSelection)
                    : ToolSearchToolCallingAdvisor.builder().toolIndex(index).maxResults(5);
            builder.toolCallingManager(TurnToolLimitWiring.create());
            return ChatClient.builder(this, ObservationRegistry.NOOP, null, null, builder)
                    .defaultAdvisors(SessionMemoryAdvisor.builder(sessions).build()).build();
        }
        void send(ChatClient client, boolean stream, String scope, ToolCallback... callbacks) {
            var request = client.prompt().tools((Object[]) callbacks).user("test")
                    .advisors(a -> a.param(MemoryAdvisor.CONVERSATION_ID, scope)
                            .param(SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY, scope));
            String text = stream ? request.stream().content().collectList().map(parts -> String.join("", parts))
                    .block(Duration.ofSeconds(10)) : request.call().content();
            assertEquals("ok", text);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void mixedDiscoveryKeepsReadAndResetsBuiltInCandidate(boolean stream) {
        var m = new Script();
        var grep = ToolSearchLoopTest.target("Grep", m.executions);
        var client = m.client(true, new DiscoveryCandidate.Names(new LuceneToolIndex(0.0f)));
        m.ask(new AssistantMessage.ToolCall("discover", "function", SEARCH, "{\"query\":\"Grep\"}"));
        m.send(client, stream, "mixed-builtins", grep);
        assertEquals(List.of("Read", SEARCH), m.names(0));
        assertEquals(List.of("Grep", "Read", SEARCH), m.names(1));
        assertEquals(0, m.executions.get());
        m.send(client, stream, "mixed-builtins", grep);
        assertEquals(List.of("Read", SEARCH), m.names(2));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void nativeIndexVsNormalizedDescription(boolean stream) {
        for (boolean normalize : List.of(false, true)) {
            var m = new Script();
            m.ask(FIND);
            m.send(m.client(false, normalize), stream, "native", m.read, m.target);
            assertEquals(List.of(SEARCH), m.names(0));
            assertEquals(normalize ? List.of(TARGET, SEARCH) : List.of(SEARCH), m.names(1));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void nativeMixedBatchProducesNonJsonErrorIn211(boolean stream) {
        var m = new Script();
        m.ask(FIND, new AssistantMessage.ToolCall("guess", "function", TARGET, "{}"));
        var failure = assertThrows(RuntimeException.class, () -> m.send(m.client(false, true), stream, "raw", m.target));
        assertTrue(failure.toString().contains("Conversion from JSON"), failure.toString());
        assertEquals(0, m.executions.get());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void identicalShortNamesRemainDistinct(boolean stream) {
        var m = new Script();
        m.ask(FIND);
        m.ask(new AssistantMessage.ToolCall("other", "function", OTHER, "{}"));
        // 两个文档都含 screenshot，默认阈值会滤掉两个 0.166 分的命中。只在此对照组取消阈值。
        var defaults = new Script();
        defaults.ask(FIND);
        defaults.send(defaults.client(true, true), stream, "two", defaults.target, defaults.other);
        assertEquals(List.of("Read", SEARCH), defaults.names(1));
        m.send(m.client(true, new DiscoveryCandidate.Names(new LuceneToolIndex(0.0f))), stream, "two", m.target, m.other);
        assertEquals(List.of("Read", TARGET, OTHER, SEARCH), m.names(1));
        assertEquals(0, m.executions.get());
        assertEquals(1, m.otherExecutions.get());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void mixedBatchMustRecoverAndExecuteOnlyOnce(boolean stream) {
        var m = new Script();
        m.ask(new AssistantMessage.ToolCall("read", "function", "Read", "{}"));
        m.ask(FIND, new AssistantMessage.ToolCall("guess", "function", TARGET, "{}"));
        m.ask(new AssistantMessage.ToolCall("again", "function", SEARCH, FIND.arguments()));
        m.ask(new AssistantMessage.ToolCall("real", "function", TARGET, "{}"));
        m.send(m.client(true, true), stream, "mixed", m.target);
        assertEquals(5, m.prompts.size());
        for (int i = 0; i < 3; i++) assertEquals(List.of("Read", SEARCH), m.names(i));
        assertEquals(List.of("Read", TARGET, SEARCH), m.names(3));
        assertEquals(1, m.reads.get());
        assertEquals(1, m.executions.get());
        var results = m.prompts.get(2).getInstructions().stream().filter(ToolResponseMessage.class::isInstance)
                .map(ToolResponseMessage.class::cast).flatMap(t -> t.getResponses().stream()).toList();
        assertTrue(results.stream().anyMatch(r -> r.id().equals("guess") && !r.responseData().equals("done")));
        assertTrue(results.stream().anyMatch(r -> r.id().equals("find") && !r.responseData().startsWith("[")));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void explicitHistoryKeepsOnlyValidAndAuthorizedReferences(boolean stream) {
        var m = new Script();
        var client = m.client(true, true);
        var errors = List.of("拒绝", "[", "null", "[3]", "[\"\"]", "[] trailing");
        for (String error : errors) assertFalse(DiscoveryCandidate.validReferences(error), error);
        var messages = List.<Message>of(new UserMessage("previous"),
                AssistantMessage.builder().content("").toolCalls(List.of(FIND,
                        new AssistantMessage.ToolCall("bad", "function", SEARCH, "{}"))).build(),
                ToolResponseMessage.builder().responses(List.of(
                        new ToolResponseMessage.ToolResponse("find", SEARCH, "[\"" + TARGET + "\",\"" + OTHER + "\"]"),
                        new ToolResponseMessage.ToolResponse("bad", SEARCH, "limit exceeded"))).build(),
                new AssistantMessage("done"));
        m.ask(new AssistantMessage.ToolCall("useValidHit", "function", TARGET, "{}"));
        var request = client.prompt().messages(messages).user("continue").tools(m.target)
                .advisors(a -> a.param(MemoryAdvisor.CONVERSATION_ID, "history")
                        .param(SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY, "history"));
        if (stream) request.stream().content().collectList().block(Duration.ofSeconds(10));
        else request.call().content();
        assertEquals(List.of(true, true), m.historyAtSelection);
        assertEquals(1, m.executions.get());
        assertEquals(0, m.otherExecutions.get());
        assertEquals(List.of("Read", TARGET, SEARCH), m.names(0));
        assertTrue(m.prompts.get(0).getInstructions().stream().filter(ToolResponseMessage.class::isInstance)
                .map(ToolResponseMessage.class::cast).flatMap(t -> t.getResponses().stream())
                .anyMatch(r -> r.id().equals("bad") && r.responseData().equals("limit exceeded")));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void realMemoryCannotRestoreRevokedCallback(boolean stream) {
        var m = new Script();
        var client = m.client(true, true);
        m.ask(FIND);
        m.send(client, stream, "main", m.target);
        m.send(client, stream, "main", m.target);
        assertTrue(m.names(1).contains(TARGET));
        assertTrue(m.prompts.get(2).getInstructions().stream().anyMatch(ToolResponseMessage.class::isInstance));
        assertEquals(List.of(false, true, false), m.historyAtSelection);
        assertEquals(List.of("Read", SEARCH), m.names(2), "历史在工具选择后才被记忆层补入");
        m.ask(FIND);
        m.send(client, stream, "sub", m.other);
        assertEquals(List.of("Read", SEARCH), m.names(3));
        assertEquals(List.of("Read", OTHER, SEARCH), m.names(4));
        var hits = m.prompts.get(4).getInstructions().stream().filter(ToolResponseMessage.class::isInstance)
                .map(ToolResponseMessage.class::cast).flatMap(t -> t.getResponses().stream())
                .filter(r -> SEARCH.equals(r.name())).map(ToolResponseMessage.ToolResponse::responseData).toList();
        assertEquals(List.of("[\"" + OTHER + "\"]"), hits, "实际搜索结果也不能泄漏主会话的注册名");
        m.ask(new AssistantMessage.ToolCall("revoked", "function", TARGET, "{}"));
        m.send(client, stream, "main", m.other);
        assertEquals(List.of("Read", SEARCH), m.names(5));
        assertEquals(0, m.executions.get());
    }
}
