package io.github.javaside.springai.codetui.agent.mcp;

import io.github.javaside.springai.codetui.agent.hooks.HookRegistry;
import io.github.javaside.springai.codetui.agent.permission.*;
import io.github.javaside.springai.codetui.agent.seam.StubListener;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import static org.junit.jupiter.api.Assertions.*;

class ToolSearchDispatchTest {
    private static List<ToolCallback> visible(ToolCallback search) {
        var prompt = new Prompt("x", ToolCallingChatOptions.builder().toolCallbacks(search).build());
        return ((ToolCallingChatOptions) ToolSearch.visible(prompt).getOptions()).getToolCallbacks();
    }

    @Test void parallelScopesAndHookBlock(@TempDir Path root) throws Exception {
        var reg = ToolSearchTest.registry(root);
        try {
            var a = reg.toolsForDispatch(n -> true, false).get(0);
            var b = reg.toolsForDispatch(n -> true, false).get(0);
            CompletableFuture.allOf(CompletableFuture.runAsync(() -> a.call("{\"query\":\"read\"}")),
                    CompletableFuture.runAsync(() -> b.call("{\"query\":\"write\"}"))).join();
            a.call("{\"query\":\"read\"}");
            assertEquals(List.of("ToolSearch", "read"), visible(a).stream().map(t -> t.getToolDefinition().name()).toList());
            assertEquals(List.of("ToolSearch", "write"), visible(b).stream().map(t -> t.getToolDefinition().name()).toList());
            var hooks = Files.writeString(root.resolve("hooks.json"), """
                    {"hooks":{"PreToolUse":[{"matcher":"ToolSearch","command":"exit 2"}]}}
                    """);
            reg.bindSearchHooks(HookRegistry.load(root, hooks, root.resolve("p"), root.resolve("trust")));
            var blocked = reg.toolsForDispatch(n -> true, false).get(0);
            assertNotEquals("[read]", blocked.call("{\"query\":\"read\"}"));
            assertEquals(List.of(blocked), visible(blocked));
        } finally { reg.close(); }
    }

    @Test void discoveryDoesNotAuthorizeTarget(@TempDir Path root) throws Exception {
        var file = Files.writeString(root.resolve("mcp.json"), """
                {"mcpServers":{"demo":{"command":"echo","enabled":false,"exposure":"deferred"}}}
                """);
        var engine = new PermissionEngine(root, new PermissionConfig(PermissionMode.DEFAULT, List.of()),
                PermissionMode.DEFAULT);
        var reg = McpRegistry.initForTest(root, new StubListener(), McpConfigLoader.loadAll(null, file), engine);
        try {
            var count = new AtomicInteger();
            var original = reg.decorate(ToolSearchLoopTest.target(ToolSearchLoopTest.TARGET, count));
            reg.addConnectedForTest("demo", List.of(original));
            var search = reg.toolsForDispatch(n -> true, false).get(0);
            search.call("{\"query\":\"demo\"}");
            var found = visible(search).get(1);
            assertSame(original, found);
            engine.addSessionRule(new PermissionRule(ToolSearchLoopTest.TARGET, null, PermissionBehavior.DENY, RuleScope.SESSION));
            assertTrue(reg.toolsForDispatch(n -> true, false).isEmpty());
            assertTrue(reg.toolsForDispatch(n -> true, true).isEmpty());
            assertNotEquals("done", found.call("{}"));
            assertEquals(0, count.get());
        } finally { reg.close(); }
    }
}
