package io.github.javaside.springai.codetui.agent.mcp;

import io.github.javaside.springai.codetui.agent.tools.TurnToolLimitWiring;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.MemoryAdvisor;
import org.springframework.ai.chat.client.advisor.toolsearch.ToolSearchToolCallingAdvisor;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.*;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.toolsearch.*;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static io.github.javaside.springai.codetui.agent.mcp.OfficialDiscoveryTest.*;

/** 子派发不挂会话记忆；两路共享父会话标识，不能因此共享当前可检索的注册名。 */
class OfficialDiscoveryScopeTest {
    static final String KEY = "test.discovery.scope";
    static final class Meter implements ToolIndex {
        final ToolIndex index = new DiscoveryCandidate.Names();
        final Set<String> live = ConcurrentHashMap.newKeySet();
        final AtomicInteger writes = new AtomicInteger();
        public void indexTool(String scope, ToolReference ref) {
            index.indexTool(scope, ref);
            writes.incrementAndGet();
            live.add(scope);
        }
        public ToolSearchResponse search(ToolSearchRequest request) { return index.search(request); }
        public void clearIndex(String scope) { index.clearIndex(scope); live.remove(scope); }
    }

    private final Meter meter = new Meter();
    private final CountDownLatch aReady = new CountDownLatch(1);
    private final CountDownLatch bReady = new CountDownLatch(1);
    private final CountDownLatch releaseB = new CountDownLatch(1);
    private final ConcurrentMap<String, String> results = new ConcurrentHashMap<>();
    private final ChatModel model = new ChatModel() {
        public ChatOptions getOptions() { return ToolCallingChatOptions.builder().build(); }
        public Flux<ChatResponse> stream(Prompt prompt) { return Flux.just(call(prompt)); }
        public ChatResponse call(Prompt prompt) {
            var messages = prompt.getInstructions();
            String id = messages.stream().filter(UserMessage.class::isInstance).findFirst().orElseThrow().getText();
            Message last = messages.get(messages.size() - 1);
            if (last instanceof ToolResponseMessage response) {
                results.put(id, response.getResponses().get(0).responseData());
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
            }
            if (id.equals("a")) { aReady.countDown(); await(bReady); }
            if (id.equals("b")) { bReady.countDown(); await(releaseB); }
            if (id.equals("fail")) throw new IllegalStateException("script failure");
            var search = new AssistantMessage.ToolCall("find", "function", SEARCH, "{\"query\":\"screenshot\"}");
            return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content("").toolCalls(List.of(search)).build())));
        }
    };
    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(10, TimeUnit.SECONDS), "派发屏障超时"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
    }

    // 默认自动注册路径每请求 copy().build()，会丢掉实例内的会话指纹，也无法可靠地回收指定实例。
    private ToolSearchToolCallingAdvisor newAdvisor() {
        return new DiscoveryCandidate.Factory(ToolSearchLoopTest.target("Read", new AtomicInteger()),
                meter, new CopyOnWriteArrayList<>()).scoped(KEY).toolCallingManager(TurnToolLimitWiring.create()).build();
    }
    private final ToolSearchToolCallingAdvisor advisor = newAdvisor();
    private final ChatClient client = ChatClient.builder(model).defaultAdvisors(advisor).build();

    // 短任务不占用主会话的 LRU，派发间仍共享同一底层索引，用独立键隔离。
    private void isolatedDispatch(String scope, String name) {
        var local = newAdvisor();
        try {
            var dispatch = ChatClient.builder(model).defaultAdvisors(local).build();
            dispatch.prompt().user(scope).tools(ToolSearchLoopTest.target(name, new AtomicInteger()))
                    .advisors(a -> a.param(MemoryAdvisor.CONVERSATION_ID, "parent").param(KEY, scope)).call().content();
        } finally { local.evictSession(scope); }
    }

    private void send(String scope, String tool, boolean stream) {
        try {
            query(scope, stream, ToolSearchLoopTest.target(tool, new AtomicInteger()));
        } finally {
            // 短生命周期派发完成就回收，主会话留给指纹缓存及 LRU。
            if (!scope.equals("main")) advisor.evictSession(scope);
        }
    }

    private void query(String scope, boolean stream, Object... tools) {
        var req = client.prompt().user(scope).tools(tools)
                .advisors(a -> a.param(MemoryAdvisor.CONVERSATION_ID, "parent").param(KEY, scope));
        if (stream) req.stream().content().collectList().block(Duration.ofSeconds(15));
        else req.call().content();
    }

    @Test void evictionRebuildsOldestButNotRecentlyUsed() {
        var tool = ToolSearchLoopTest.target(TARGET, new AtomicInteger());
        for (int i = 0; i < 8; i++) query("session" + i, false, tool);
        query("session0", true, tool);
        query("session8", false, tool);
        assertEquals(9, meter.writes.get());
        assertEquals(8, meter.live.size());
        assertFalse(meter.live.contains("session1"));
        assertTrue(meter.live.contains("session0"));
        query("session1", false, tool);
        assertEquals(10, meter.writes.get());
        Set.copyOf(meter.live).forEach(advisor::evictSession);
    }

    @Test void reloadHidesPreviousTools(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var file = root.resolve("mcp.json");
        var reg = ToolSearchTest.registry(root);
        try {
            for (boolean hidden : List.of(false, true)) {
                java.nio.file.Files.writeString(file, """
                        {"mcpServers":{"demo":{"enabled":false,"command":"echo","exposure":"%s"},
                        "other":{"enabled":false,"command":"echo","exposure":"deferred"}}}
                        """.formatted(hidden ? "hidden" : "deferred"));
                reg.reload(McpConfigLoader.loadAll(null, file));
                reg.addConnectedForTest("demo", List.of(ToolSearchLoopTest.target(TARGET, new AtomicInteger())));
                reg.addConnectedForTest("other", List.of(ToolSearchLoopTest.target("mcp__other__help", new AtomicInteger())));
                var callbacks = reg.authorizedGroups(false).stream().flatMap(g -> g.tools().stream()).toArray();
                query("main", true, callbacks);
                assertEquals(hidden ? "[]" : "[\"" + TARGET + "\"]", results.remove("main"));
            }
            reg.reload(List.of());
            assertTrue(reg.authorizedGroups(false).isEmpty());
            query("main", false);
            assertFalse(meter.live.contains("main"));
            // 原生 Advisor 在空表下仍提供搜索入口，但绝不能查出已移除服务。
            assertEquals("[]", results.remove("main"));
        } finally { reg.close(); advisor.evictSession("main"); }
    }

    @Test void inFlightSearchSurvivesOtherSessionsFillingCache() throws Exception {
        var pool = Executors.newSingleThreadExecutor();
        try {
            var a = pool.submit(() -> isolatedDispatch("a", TARGET));
            await(aReady);
            for (int i = 0; i < 9; i++) query("other" + i, false, ToolSearchLoopTest.target(OTHER, new AtomicInteger()));
            assertEquals(9, meter.live.size(), "8 个缓存会话 + 1 个独立派发");
            bReady.countDown();
            a.get(15, TimeUnit.SECONDS);
            assertEquals("[\"" + TARGET + "\"]", results.get("a"));
        } finally {
            bReady.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
            Set.copyOf(meter.live).forEach(advisor::evictSession);
        }
    }

    @Test void overlappingSearchesMustNotReturnSiblingNames() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> send("a", TARGET, false));
            await(aReady);
            var b = pool.submit(() -> send("b", OTHER, true));
            a.get(15, TimeUnit.SECONDS);
            assertEquals("[\"" + TARGET + "\"]", results.get("a"));
            assertEquals(Set.of("b"), meter.live);
            releaseB.countDown();
            b.get(15, TimeUnit.SECONDS);
            assertTrue(meter.live.isEmpty());
            assertEquals("[\"" + OTHER + "\"]", results.get("b"));
        } finally {
            releaseB.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test void reusedScopeInvalidatesOnChange() {
        send("main", TARGET, false);
        send("main", TARGET, true);
        assertEquals(1, meter.writes.get());
        assertEquals("[\"" + TARGET + "\"]", results.remove("main"));
        send("main", OTHER, false);
        assertEquals("[\"" + OTHER + "\"]", results.remove("main"));
        assertEquals(2, meter.writes.get());
        assertEquals(Set.of("main"), meter.live);
        advisor.evictSession("main");
        assertTrue(meter.live.isEmpty());
        send("main", OTHER, false);
        assertEquals(3, meter.writes.get());
        assertEquals("[\"" + OTHER + "\"]", results.get("main"));
        advisor.evictSession("main");
    }

    @Test void failureDisposesOnlyDispatchScope() {
        send("main", TARGET, false);
        for (boolean stream : List.of(false, true)) {
            var error = assertThrows(IllegalStateException.class, () -> send("fail", OTHER, stream));
            assertEquals("script failure", error.getMessage());
            assertEquals(Set.of("main"), meter.live);
        }
        assertEquals(3, meter.writes.get());
        advisor.evictSession("main");
    }
}
