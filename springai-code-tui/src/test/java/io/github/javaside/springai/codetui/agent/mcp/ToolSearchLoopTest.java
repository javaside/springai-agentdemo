package io.github.javaside.springai.codetui.agent.mcp;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;
import static org.junit.jupiter.api.Assertions.*;

class ToolSearchLoopTest {
    static final String TARGET = "mcp__demo__read";
    static ToolCallback target(String name, AtomicInteger calls) {
        return new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return DefaultToolDefinition.builder().name(name).description("inspect file").inputSchema("{}").build();
            }
            public String call(String input) { calls.incrementAndGet(); return "done"; }
        };
    }

    static List<ToolCallback> discover(McpDiscoveryAdvisor advisor, ToolCallback snapshot, String query, boolean stream) {
        return discover(advisor, snapshot, query, stream, "test-" + query);
    }

    private static List<ToolCallback> discover(McpDiscoveryAdvisor advisor, ToolCallback snapshot, String query,
                                               boolean stream, String scope) {
        var model = new OfficialDiscoveryTest.Script();
        model.ask(new AssistantMessage.ToolCall("find", "function", "toolSearchTool", "{\"query\":\"" + query + "\"}"));
        var client = ChatClient.builder(model).defaultAdvisors(advisor).build();
        var request = client.prompt().user("test").tools(snapshot).advisors(a -> a.param(McpDiscoveryAdvisor.SCOPE, scope));
        if (stream) request.stream().content().collectList().block(Duration.ofSeconds(10));
        else request.call().content();
        assertEquals(List.of("toolSearchTool"), model.names(0));
        var options = (ToolCallingChatOptions) model.prompts.get(1).getOptions();
        return options.getToolCallbacks().stream().filter(t -> !t.getToolDefinition().name().equals("toolSearchTool")).toList();
    }

    @Test void reloadRebindsOwnersDespiteIdenticalDefinitions() {
        var advisor = McpDiscoveryAdvisor.create();
        var calls = new AtomicInteger();
        var anchor = target("mcp__doc__list", calls);
        String name = "mcp__doc__archive__read";
        try {
            // 保留 doc 的另一项，防止无精确服务时的全文检索掩盖错误归属。
            for (boolean stream : List.of(false, true)) {
                for (String owner : List.of("doc", "doc__archive", "doc")) {
                    var moved = target(name, calls);
                    var snapshot = advisor.deferred(List.of(anchor, moved),
                            Map.of("mcp__doc__list", "doc", name, owner), t -> t);
                    var actual = discover(advisor, snapshot, "doc", stream, "reload");
                    assertEquals(owner.equals("doc") ? Set.of(anchor, moved) : Set.of(anchor), Set.copyOf(actual));
                }
            }
            assertEquals(0, calls.get());
        } finally { advisor.close(); }
    }

    @Test void concurrentSessionsAndChildrenKeepTheirAuthorizedOwners() throws Exception {
        var main = McpDiscoveryAdvisor.create();
        var first = main.newDispatch();
        var second = main.newDispatch();
        var pool = Executors.newFixedThreadPool(4);
        var ready = new CyclicBarrier(4);
        var calls = new AtomicInteger();
        try {
            var advisors = List.of(main, main, first, second);
            var tasks = java.util.stream.IntStream.range(0, 4).mapToObj(i -> pool.submit(() -> {
                var advisor = advisors.get(i);
                String local = "mcp__doc__local" + i;
                String shared = "mcp__doc__archive__read";
                var anchor = target(local, calls);
                var moved = target(shared, calls);
                boolean nested = i % 2 != 0;
                var snapshot = advisor.deferred(List.of(anchor, moved),
                        Map.of(local, "doc", shared, nested ? "doc__archive" : "doc"), tool -> {
                    // 四个目录都初始化后再允许首次搜索，避免靠线程调度碰运气。
                    try { ready.await(10, TimeUnit.SECONDS); }
                    catch (Exception e) { throw new AssertionError(e); }
                    return tool;
                });
                var actual = discover(advisor, snapshot, "doc", false, i == 1 ? "other" : "same");
                assertEquals(nested ? Set.of(anchor) : Set.of(anchor, moved), Set.copyOf(actual));
                return true;
            })).toList();
            for (var task : tasks) task.get(25, TimeUnit.SECONDS);
            assertEquals(0, calls.get());
        } finally {
            pool.shutdownNow();
            second.close(); first.close(); main.close();
        }
    }

    @Test void blocking() { loop(false); }
    @Test void streaming() { loop(true); }
    private void loop(boolean stream) {
        var advisor = McpDiscoveryAdvisor.create();
        try {
            var calls = new AtomicInteger();
            var original = target(TARGET, calls);
            var snapshot = advisor.deferred(List.of(original), t -> t);
            for (int turn = 0; turn < 2; turn++) {
                assertEquals(List.of(original), discover(advisor, snapshot, "demo", stream));
            }
            assertEquals(0, calls.get());
        } finally { advisor.close(); }
    }
}
