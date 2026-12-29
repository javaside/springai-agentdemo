package io.github.javaside.springai.codetui.agent.mcp;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.*;
import org.springframework.ai.tool.toolsearch.*;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

class SemanticSearchTest {
    static final String CAPTURE = "mcp__web__capture";
    static final String LIST = "mcp__files__list";
    static final List<ToolReference> DOCS = List.of(new ToolReference(CAPTURE, null, "save page"),
            new ToolReference(LIST, null, "inspect directory"));
    final Map<String,String> env = new HashMap<>();
    final List<String> calls = new CopyOnWriteArrayList<>();
    HttpServer server;
    volatile int status = 200;
    volatile int delay;
    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                var json = new ObjectMapper();
                var input = json.readTree(exchange.getRequestBody().readAllBytes()).path("input");
                String path = exchange.getRequestURI().getPath();
                calls.add(path + ":" + input + ":" + (exchange.getRequestHeaders().getFirst("Authorization") != null));
                if (delay > 0) try { Thread.sleep(delay); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                List<String> rows = new ArrayList<>();
                for (var text : input) {
                    String vector = text.asString().contains("directory") ? "[0,1]" : "[1,0]";
                    rows.add(path.equals("/api/embed") ? vector : "{\"index\":" + rows.size() + ",\"embedding\":" + vector + "}");
                }
                String key = path.equals("/api/embed") ? "embeddings" : "data";
                var response = ("{\"" + key + "\":" + rows + "}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        env.put("CODETUI_EMBEDDING_BASE_URL", "http://127.0.0.1:" + server.getAddress().getPort());
        env.put("CODETUI_EMBEDDING_MODEL", "fixture");
        env.put("CODETUI_EMBEDDING_PROVIDER", "ollama");
        env.put("CODETUI_TOOL_SEARCH_STRATEGY", "vector");
        env.put("OPENAI_API_KEY", UUID.randomUUID().toString());
    }
    @AfterEach void stop() { server.stop(0); }
    static List<String> search(ToolIndex index, String scope, String query) {
        return index.search(new ToolSearchRequest(scope, query, 5, null)).toolReferences().stream().map(ToolReference::toolName).toList();
    }
    @Test void replacingCatalogDiscardsInFlightMatches() throws Exception {
        var started = new java.util.concurrent.CountDownLatch(1);
        var resume = new java.util.concurrent.CountDownLatch(1);
        server.createContext("/api/embed", exchange -> {
            try (exchange) {
                var input = new ObjectMapper().readTree(exchange.getRequestBody().readAllBytes()).path("input");
                started.countDown();
                try { if (!resume.await(10, java.util.concurrent.TimeUnit.SECONDS)) return; }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                var rows = Collections.nCopies(input.size(), List.of(1, 0));
                var bytes = new ObjectMapper().writeValueAsBytes(Map.of("embeddings", rows));
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        env.put("CODETUI_EMBEDDING_FALLBACK", "strict");
        var index = new McpDiscoveryAdvisor.Names(SemanticSearch.from(env));
        var worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            index.indexTools("a", List.of(DOCS.get(0)));
            var pending = worker.submit(() -> search(index, "a", "photograph"));
            assertTrue(started.await(10, java.util.concurrent.TimeUnit.SECONDS));
            index.indexTools("a", List.of(DOCS.get(1)));
            resume.countDown();
            assertEquals(List.of(), pending.get(10, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(List.of(LIST), search(index, "a", LIST));
        } finally {
            resume.countDown();
            worker.shutdownNow();
            index.clearIndex("a");
        }
    }

    @Test void replacingCatalogCannotSendRevokedTools() {
        var config = SemanticSearch.from(env);
        var index = new McpDiscoveryAdvisor.Names(config);
        index.indexTools("a", DOCS);
        index.indexTools("a", List.of(DOCS.get(1)));
        assertTrue(search(index, "a", "photograph").isEmpty());
        assertFalse(calls.toString().contains("save page"));
        assertTrue(search(index, "a", CAPTURE).isEmpty());
    }
    @Test void fusionCombinesBothListsAndDeduplicates() {
        var third = new ToolReference("third", null, "extra");
        assertEquals(List.of(DOCS.get(1), DOCS.get(0), third), SemanticSearch.fuse(DOCS, List.of(third, DOCS.get(1))));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"lucene", "vector", "hybrid"})
    void configuredLimitSurvivesChildDispatch(String strategy) {
        env.put("CODETUI_TOOL_SEARCH_STRATEGY", strategy);
        var targets = java.util.stream.IntStream.range(0, 12).mapToObj(i ->
                ToolSearchLoopTest.target("mcp__demo__capture_" + i, new java.util.concurrent.atomic.AtomicInteger())).toList();
        String query = strategy.equals("lucene") ? "capture" : "photograph";
        for (int limit : List.of(1, 3, 10)) {
            try (var main = McpDiscoveryAdvisor.create(env, limit); var child = main.newDispatch()) {
                var snapshot = main.deferred(targets, t -> t);
                assertEquals(limit, ToolSearchLoopTest.discover(main, snapshot, query, true).size(), "主回合");
                assertEquals(limit, ToolSearchLoopTest.discover(child, snapshot, query, false).size(), "子派发");
            }
        }
    }
    @Test void dispatchRetainsFallbackAfterAdvisorClose(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) {
        status = 503;
        var dispatch = new io.github.javaside.springai.codetui.agent.discovery.ToolDispatch(root,null,null,null,null,root.resolve("tools.json"),env);
        var target = ToolSearchLoopTest.target(CAPTURE, new java.util.concurrent.atomic.AtomicInteger());
        try (var first = dispatch.advisor()) {
            ToolSearchLoopTest.discover(first, first.deferred(List.of(target), t -> t), "photograph", true);
        }
        assertTrue(dispatch.status().contains("降级 lucene"),dispatch.status());
        assertTrue(dispatch.status().contains("503"));
        int count = calls.size();
        try (var next = dispatch.advisor()) {
            ToolSearchLoopTest.discover(next, next.deferred(List.of(target), t -> t), "photograph", false);
        }
        assertEquals(count, calls.size(), "冷却期间不得再次请求");
    }
    @Test void productionAdvisorUsesConfiguredModelAndChildScope() {
        var main = McpDiscoveryAdvisor.create(env);
        var child = main.newDispatch();
        try {
            var target = ToolSearchLoopTest.target(CAPTURE, new java.util.concurrent.atomic.AtomicInteger());
            var snapshot = main.deferred(List.of(target), t -> t);
            assertEquals(List.of(target), ToolSearchLoopTest.discover(main, snapshot, "photograph", true));
            assertTrue(main.status().contains("vector · ollama"));
            int requests = calls.size();
            assertEquals(List.of(target), ToolSearchLoopTest.discover(child, snapshot, "photograph", false));
            assertEquals(requests, calls.size());
        } finally { child.close(); main.close(); }
    }
    @Test void explicitEmbeddingCredentialsOnlyAndRedactedFailure() {
        String secret = UUID.randomUUID().toString();
        env.put("CODETUI_EMBEDDING_API_KEY", secret);
        env.put("CODETUI_EMBEDDING_PROVIDER", "openai-compatible");
        status = 401;
        var config = SemanticSearch.from(env);
        var index = new McpDiscoveryAdvisor.Names(config);
        index.indexTools("a", DOCS);
        assertEquals(List.of(LIST), search(index, "a", "inspect"));
        assertTrue(calls.get(0).endsWith(":true"));
        assertFalse(config.status().contains(secret));
        assertTrue(config.status().contains("401"));
    }
    @Test void defaultDoesNotSendAnything() {
        env.remove("CODETUI_TOOL_SEARCH_STRATEGY");
        var index = new McpDiscoveryAdvisor.Names(SemanticSearch.from(env));
        index.indexTools("a", DOCS);
        assertTrue(search(index, "a", "photograph").isEmpty());
        assertTrue(calls.isEmpty());
    }
    @Test void bothProtocolsCacheAndIsolate() {
        for (String provider : List.of("ollama", "openai-compatible")) {
            calls.clear();
            env.put("CODETUI_EMBEDDING_PROVIDER", provider);
            var config = SemanticSearch.from(env);
            var index = new McpDiscoveryAdvisor.Names(config);
            index.indexTools("a", DOCS);
            assertTrue(calls.isEmpty());
            assertEquals(List.of(CAPTURE), search(index, "a", "photograph"));
            assertTrue(calls.get(0).startsWith(provider.equals("ollama") ? "/api/embed:" : "/embeddings:"));
            assertTrue(calls.stream().allMatch(c -> c.endsWith(":false")));
            int count = calls.size();
            assertEquals(List.of(CAPTURE), search(index, "a", "photograph"));
            assertEquals(count, calls.size());
            var sub = new McpDiscoveryAdvisor.Names(config);
            sub.indexTool("b", DOCS.get(1));
            assertTrue(search(sub, "b", "photograph").isEmpty());
            assertEquals(count, calls.size());
            index.clearIndex("a");
            index.indexTool("a", DOCS.get(1));
            assertTrue(search(index, "a", "photograph").isEmpty());
        }
    }
    @Test void hybridAndExplicitFailurePolicy() {
        env.put("CODETUI_TOOL_SEARCH_STRATEGY", "hybrid");
        var config = SemanticSearch.from(env);
        var index = new McpDiscoveryAdvisor.Names(config);
        index.indexTools("a", DOCS);
        assertTrue(search(index, "a", "photograph").contains(CAPTURE));
        status = 503;
        assertEquals(List.of(LIST), search(index, "a", "inspect"));
        assertTrue(config.status().contains("降级"));
        env.put("CODETUI_EMBEDDING_FALLBACK", "strict");
        var strict = new McpDiscoveryAdvisor.Names(SemanticSearch.from(env));
        strict.indexTools("b", DOCS);
        assertThrows(IllegalStateException.class, () -> search(strict, "b", "inspect"));
    }
    @Test void refusesInsecureRemoteEndpoint() {
        env.put("CODETUI_EMBEDDING_BASE_URL", "http://example.org");
        assertThrows(IllegalArgumentException.class, () -> SemanticSearch.from(env));
    }
    @Test void oneDeadlineCoversIndexAndQuery() {
        delay = 650;
        env.put("CODETUI_EMBEDDING_TIMEOUT_SECONDS", "1");
        var config = SemanticSearch.from(env);
        var index = new McpDiscoveryAdvisor.Names(config);
        index.indexTools("a", DOCS);
        assertEquals(List.of(LIST), search(index, "a", "inspect"));
        assertTrue(config.status().contains("超时"));
        int attempts = calls.size();
        search(index, "a", "other");
        assertEquals(attempts, calls.size());
    }
    @Test void timeoutFallsBack() {
        delay = 1800;
        env.put("CODETUI_EMBEDDING_TIMEOUT_SECONDS", "1");
        var config = SemanticSearch.from(env);
        var index = new McpDiscoveryAdvisor.Names(config);
        index.indexTools("a", DOCS);
        assertEquals(List.of(LIST), search(index, "a", "inspect"));
        assertTrue(config.status().contains("超时"));
    }
}
