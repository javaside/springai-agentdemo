package io.github.javaside.springai.codetui.agent.mcp;

import java.time.Duration;
import java.util.List;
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
        var model = new OfficialDiscoveryTest.Script();
        model.ask(new AssistantMessage.ToolCall("find", "function", "toolSearchTool", "{\"query\":\"" + query + "\"}"));
        var client = ChatClient.builder(model).defaultAdvisors(advisor).build();
        var request = client.prompt().user("test").tools(snapshot).advisors(a -> a.param(McpDiscoveryAdvisor.SCOPE, "test-" + query));
        if (stream) request.stream().content().collectList().block(Duration.ofSeconds(10));
        else request.call().content();
        assertEquals(List.of("toolSearchTool"), model.names(0));
        var options = (ToolCallingChatOptions) model.prompts.get(1).getOptions();
        return options.getToolCallbacks().stream().filter(t -> !t.getToolDefinition().name().equals("toolSearchTool")).toList();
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
