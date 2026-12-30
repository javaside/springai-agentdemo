package io.github.javaside.springai.codetui.agent.mcp;

import com.sun.net.httpserver.HttpServer;
import io.github.javaside.springai.codetui.agent.hooks.HookRegistry;
import io.github.javaside.springai.codetui.agent.llm.ZhipuProvider;
import io.github.javaside.springai.codetui.agent.permission.*;
import io.github.javaside.springai.codetui.agent.seam.StubListener;
import io.github.javaside.springai.codetui.agent.tools.*;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.MemoryAdvisor;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;

import static io.github.javaside.springai.codetui.agent.mcp.OfficialDiscoveryTest.SEARCH;
import static io.github.javaside.springai.codetui.agent.mcp.OfficialDiscoveryTest.TARGET;
import static org.junit.jupiter.api.Assertions.*;

/** 只向回环地址发送请求。服务端不预先隐藏失败：按固定轮次返回工具调用，断言在客户端完成。 */
class OfficialDiscoveryWireTest {
    @org.junit.jupiter.api.Test
    void reconnectWhileAwaitingApprovalExecutesNeitherGeneration(@TempDir Path root) throws Exception {
        var config = Files.writeString(root.resolve("mcp.json"),
                "{\"mcpServers\":{\"demo\":{\"command\":\"echo\",\"enabled\":false,\"exposure\":\"direct\"}}}");
        var listener = new StubListener();
        var ask = new PermissionRule(TARGET, null, PermissionBehavior.ASK, RuleScope.SESSION);
        var engine = new PermissionEngine(root, new PermissionConfig(PermissionMode.DEFAULT, List.of(ask)), PermissionMode.DEFAULT);
        var registry = McpRegistry.initForTest(root, listener, McpConfigLoader.loadAll(null, config), engine);
        var pending = new java.util.concurrent.CompletableFuture<io.github.javaside.springai.codetui.agent.seam.PermissionRequest>();
        var oldCalls = new AtomicInteger();
        var newCalls = new AtomicInteger();
        var worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var old = new PermissionCallback(ToolSearchLoopTest.target(TARGET, oldCalls), engine, (turn, req) -> pending.complete(req));
            registry.addConnectedForTest("demo", List.of(old));
            var dispatch = new io.github.javaside.springai.codetui.agent.discovery.ToolDispatch(root, registry, engine, listener, null);
            var callback = dispatch.callbacks(dispatch.resolve(List.of(), n -> true, false)).stream()
                    .filter(t -> t.getToolDefinition().name().equals(TARGET)).findFirst().orElseThrow();
            var call = worker.submit(() -> callback.call("{}"));
            var approval = pending.get(5, java.util.concurrent.TimeUnit.SECONDS);
            registry.addConnectedForTest("demo", List.of(ToolSearchLoopTest.target(TARGET, newCalls)));
            approval.responder().respond(io.github.javaside.springai.codetui.agent.seam.PermissionOutcome.ALLOW_ONCE);
            var failure = assertThrows(java.util.concurrent.ExecutionException.class, () -> call.get(5, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(failure.getCause().getMessage().contains("已失效"));
            assertEquals(0, oldCalls.get());
            assertEquals(0, newCalls.get());
        } finally { worker.shutdownNow(); registry.close(); }
    }

    enum Scenario { ALLOW, BACKGROUND_ASK, DENY_SEARCH, BLOCK_SEARCH }
    private static final ObjectMapper JSON = new ObjectMapper();

    @ParameterizedTest @EnumSource(Scenario.class)
    void searchAndExecutionHaveIndependentGates(Scenario scenario, @TempDir Path root) throws Exception {
        boolean denied = scenario == Scenario.DENY_SEARCH || scenario == Scenario.BLOCK_SEARCH;
        List<PermissionRule> rules = new ArrayList<>();
        rules.add(new PermissionRule(TARGET, null, scenario == Scenario.BACKGROUND_ASK
                ? PermissionBehavior.ASK : PermissionBehavior.ALLOW, RuleScope.SESSION));
        if (scenario == Scenario.DENY_SEARCH) {
            rules.add(new PermissionRule("ToolSearch", null, PermissionBehavior.DENY, RuleScope.SESSION));
        }
        var engine = new PermissionEngine(root, new PermissionConfig(PermissionMode.DEFAULT, rules), PermissionMode.DEFAULT);
        var listener = new StubListener();
        var user = root.resolve("user-hooks.json");
        if (scenario == Scenario.BLOCK_SEARCH) Files.writeString(user, """
                {"hooks":{"PreToolUse":[{"matcher":"ToolSearch","command":"echo blocked-search >&2; exit 2"}]}}
                """);
        var hooks = HookRegistry.load(root, user, root.resolve("project.json"), root.resolve("trust.json"));
        UnaryOperator<ToolCallback> gate = raw -> new PermissionCallback(
                new ToolEventCallback(raw, listener, null, hooks), engine, listener);
        var mcp = McpRegistry.initForTest(root, listener, List.of(), engine);
        var count = new AtomicInteger();
        List<JsonNode> bodies = new CopyOnWriteArrayList<>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            try (exchange) {
                bodies.add(JSON.readTree(exchange.getRequestBody().readAllBytes()));
                int round = bodies.size();
                String tool = round == 1 ? SEARCH : round == 2 && !denied ? TARGET : null;
                byte[] bytes = response(tool, round);
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            var model = new ZhipuProvider("offline", "http://127.0.0.1:" + server.getAddress().getPort()).chatModel();
            var search = mcp.discovery().deferred(List.of(mcp.decorate(ToolSearchLoopTest.target(TARGET, count))), gate);
            var service = DefaultSessionService.builder().sessionRepository(InMemorySessionRepository.builder().build()).build();
            var client = ChatClient.builder(model).defaultAdvisors(SessionMemoryAdvisor.builder(service).build()).build();
            var request = client.prompt().user("test").tools(ToolSearchLoopTest.target("Read", new AtomicInteger()), search)
                    .advisors(mcp.discovery())
                    .advisors(a -> a.param(McpDiscoveryAdvisor.SCOPE, "wire")
                            .param(SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY, "wire"));
            var turn = new io.github.javaside.springai.codetui.agent.session.ToolTurn(String::length);
            var context = new HashMap<String, Object>();
            context.put(io.github.javaside.springai.codetui.agent.session.ToolTurn.KEY, turn);
            if (scenario == Scenario.BACKGROUND_ASK) context.put(ToolEventCallback.BACKGROUND_TASK_ID_KEY, "bg1");
            request.toolContext(context);
            assertEquals("ok", request.stream().content().collectList().map(parts -> String.join("", parts))
                    .block(Duration.ofSeconds(15)));
            assertEquals(denied ? 2 : 3, bodies.size());
            for (int i = 0; i < bodies.size(); i++) {
                List<String> names = new ArrayList<>();
                for (var t : bodies.get(i).path("tools")) names.add(t.path("function").path("name").asString());
                Collections.sort(names);
                assertEquals(i == 0 || denied ? List.of("Read", SEARCH) : List.of("Read", TARGET, SEARCH), names);
            }
            assertEquals(scenario == Scenario.ALLOW ? 1 : 0, count.get());
            var stats = turn.snapshot("完成");
            assertEquals(scenario == Scenario.ALLOW ? 1 : 0, stats.attempts());
            assertEquals(denied ? 0 : 1, stats.searches());
            String searchResult = result(bodies.get(1), "call1");
            if (denied) {
                assertFalse(searchResult.contains(TARGET));
                if (scenario == Scenario.BLOCK_SEARCH) assertTrue(searchResult.contains("blocked-search"), searchResult);
                else assertTrue(searchResult.startsWith("Permission denied: 已被 deny 规则 ToolSearch(*)"), searchResult);
            } else {
                assertEquals("[\"" + TARGET + "\"]", searchResult);
                String actual = result(bodies.get(2), "call2");
                if (scenario == Scenario.ALLOW) assertEquals("done", actual);
                else {
                    assertTrue(actual.contains("后台任务不能弹出审批面板"), actual);
                    assertTrue(actual.contains("命中 ask 规则 " + TARGET + "(*)"), actual);
                }
            }
        } finally {
            server.stop(0);
            mcp.close();
        }
    }

    private static String result(JsonNode body, String id) {
        for (var message : body.path("messages")) {
            if (id.equals(message.path("tool_call_id").asString(""))) return message.path("content").asString();
        }
        throw new AssertionError("缺少工具响应 " + id);
    }

    private static byte[] response(String tool, int round) {
        var delta = JSON.createObjectNode().put("role", "assistant");
        if (tool == null) delta.put("content", "ok");
        else delta.putArray("tool_calls").addObject().put("index", 0).put("type", "function").put("id", "call" + round)
                .putObject("function").put("name", tool).put("arguments", round == 1 ? "{\"query\":\"screenshot\"}" : "{}");
        return """
                data: {"id":"x","choices":[{"index":0,"delta":%s,"finish_reason":null}],"created":1,"model":"glm-5.4","object":"chat.completion.chunk"}

                data: {"id":"x","choices":[{"index":0,"delta":{},"finish_reason":"%s"}],"created":1,"model":"glm-5.4","object":"chat.completion.chunk"}

                data: [DONE]

                """.formatted(delta, tool == null ? "stop" : "tool_calls").getBytes(StandardCharsets.UTF_8);
    }
}
