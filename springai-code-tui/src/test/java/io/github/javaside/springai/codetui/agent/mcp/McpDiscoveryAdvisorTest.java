package io.github.javaside.springai.codetui.agent.mcp;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.toolsearch.ToolReference;
import org.springframework.ai.tool.toolsearch.ToolSearchRequest;
import static org.junit.jupiter.api.Assertions.*;

class McpDiscoveryAdvisorTest {
    @Test void removedDuringSearchIsNotDeclared(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var m = new OfficialDiscoveryTest.Script();
        var file = java.nio.file.Files.writeString(root.resolve("mcp.json"),
                "{\"mcpServers\":{\"demo\":{\"command\":\"echo\",\"enabled\":false,\"exposure\":\"deferred\"}}}");
        var listener = new io.github.javaside.springai.codetui.ui.ConversationState();
        var registry = McpRegistry.initForTest(root,listener,McpConfigLoader.loadAll(null,file));
        registry.addConnectedForTest("demo",List.of(m.target));
        var dispatch = new io.github.javaside.springai.codetui.agent.discovery.ToolDispatch(root,registry,registry.permissionEngine(),listener,null);
        try (var advisor = dispatch.advisor()) {
            var callbacks = dispatch.callbacks(dispatch.resolve(List.of(m.read),n -> true,false));
            registry.reload(List.of());
            m.ask(new org.springframework.ai.chat.messages.AssistantMessage.ToolCall("s","function","toolSearchTool",
                    "{\"query\":\"" + OfficialDiscoveryTest.TARGET + "\"}"));
            org.springframework.ai.chat.client.ChatClient.builder(m).defaultAdvisors(advisor).build().prompt()
                    .user("test").tools(callbacks.toArray()).advisors(a -> a.param(McpDiscoveryAdvisor.SCOPE,"removed")).call().content();
            assertFalse(m.names(1).contains(OfficialDiscoveryTest.TARGET));
        } finally { registry.close(); }
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void productionRecoversMixedBatchWithoutIndexingDirectTools(boolean stream) {
        var m = new OfficialDiscoveryTest.Script();
        var advisor = McpDiscoveryAdvisor.create();
        try {
            var client = org.springframework.ai.chat.client.ChatClient.builder(m).defaultAdvisors(advisor).build();
            var search = advisor.deferred(List.of(m.target), t -> t);
            String name = OfficialDiscoveryTest.TARGET;
            String query = "{\"query\":\"take screenshot\"}";
            m.ask(new org.springframework.ai.chat.messages.AssistantMessage.ToolCall("s", "function", "toolSearchTool", query),
                    new org.springframework.ai.chat.messages.AssistantMessage.ToolCall("early", "function", name, "{}"));
            m.ask(new org.springframework.ai.chat.messages.AssistantMessage.ToolCall("again", "function", "toolSearchTool", query));
            m.ask(new org.springframework.ai.chat.messages.AssistantMessage.ToolCall("late", "function", name, "{}"));
            var request = client.prompt().user("test").tools(m.read, search).advisors(a -> a.param(McpDiscoveryAdvisor.SCOPE, "mixed"));
            if (stream) request.stream().content().collectList().block(java.time.Duration.ofSeconds(10));
            else request.call().content();
            assertEquals(List.of("Read", "toolSearchTool"), m.names(1));
            assertEquals(List.of("Read", name, "toolSearchTool"), m.names(2));
            assertEquals(1, m.executions.get());
        } finally { advisor.close(); }
    }

    @Test void operationNameOutranksRepeatedDescriptionAndReturnsOriginalCallbackName() {
        var index = new McpDiscoveryAdvisor.Names();
        try {
            String target = "mcp__browser_use__browser_screenshot";
            index.indexTools("s", List.of(new ToolReference("mcp__pencil__browser", null,
                    "browser screenshot ".repeat(40)), new ToolReference(target, null, "capture")));
            var hits = index.search(new ToolSearchRequest("s", "browser screenshot", 5, null)).toolReferences();
            assertEquals(target, hits.get(0).toolName());
            assertEquals(target, index.search(new ToolSearchRequest("s", target, 1, null)).toolReferences().get(0).toolName());
            index.clearIndex("s");
            assertTrue(index.search(new ToolSearchRequest("s", target, 5, null)).toolReferences().isEmpty());
        } finally { index.clearIndex("s"); }
    }
}
