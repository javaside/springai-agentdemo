package io.github.javaside.springai.codetui.agent.mcp;

import io.github.javaside.springai.codetui.ui.ConversationState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.ai.tool.ToolCallback;
import static org.junit.jupiter.api.Assertions.*;

class ToolSearchTest {
    @Test void ranksAndLimitsWithoutExecuting() {
        var calls = new AtomicInteger();
        var tools = List.of("read1", "read2", "read3", "read4", "read5", "read6", "read").stream()
                .map(name -> ToolSearchLoopTest.target(name, calls)).toList();
        var advisor = McpDiscoveryAdvisor.create();
        try {
            var snapshot = advisor.deferred(tools, t -> t);
            assertEquals(List.of(tools.get(6)), ToolSearchLoopTest.discover(advisor, snapshot, "READ", false));
            assertEquals(5, ToolSearchLoopTest.discover(advisor, snapshot, "inspect", false).size());
            assertTrue(ToolSearchLoopTest.discover(advisor, snapshot, " ", false).isEmpty());
            assertTrue(ToolSearchLoopTest.discover(advisor, snapshot, "unknown", false).isEmpty());
        } finally { advisor.close(); }
        assertEquals(0, calls.get());
    }

    static McpRegistry registry(Path root) throws Exception {
        var path = root.resolve("mcp.json");
        Files.writeString(path, """
                {"mcpServers":{"demo":{"command":"echo","enabled":false,"exposure":"deferred"},
                "private":{"command":"echo","enabled":false,"exposure":"hidden"}}}
                """);
        var reg = McpRegistry.initForTest(root, new ConversationState(), McpConfigLoader.loadAll(null, path));
        var calls = new AtomicInteger();
        reg.addConnectedForTest("demo", List.of(ToolSearchLoopTest.target("read", calls), ToolSearchLoopTest.target("write", calls)));
        reg.addConnectedForTest("private", List.of(ToolSearchLoopTest.target("secret", calls)));
        return reg;
    }

    @Test void filterBeforeDiscovery(@TempDir Path root) throws Exception {
        var reg = registry(root);
        try {
            assertTrue(reg.toolsForDispatch(n -> !n.equals("ToolSearch"), false).isEmpty());
            assertTrue(reg.toolsForDispatch(n -> n.equals("ToolSearch"), false).isEmpty());
            assertEquals(List.of("read"), reg.toolsForDispatch(Set.of("read", "secret")::contains, true)
                    .stream().map(t -> t.getToolDefinition().name()).toList());
            List<ToolCallback> allowed = reg.toolsForDispatch(n -> !n.equals("write"), false);
            assertEquals(1, allowed.size());
            var hits = ToolSearchLoopTest.discover(reg.discovery(), allowed.get(0), "inspect", false);
            assertEquals(List.of("read"), hits.stream().map(t -> t.getToolDefinition().name()).toList());
        } finally { reg.close(); }
    }
}
