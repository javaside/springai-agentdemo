package io.github.javaside.springai.codetui.agent;

import com.sun.net.httpserver.HttpServer;
import io.github.javaside.springai.codetui.agent.llm.*;
import io.github.javaside.springai.codetui.agent.mcp.*;
import io.github.javaside.springai.codetui.agent.subagent.SubagentSpec;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.*;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

class ToolSearchWireTest {
    private static final String NAME = "mcp__demo__read";
    private static ToolCallback tool(String name) {
        return new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return DefaultToolDefinition.builder().name(name).description("demo").inputSchema("{\"type\":\"object\"}").build();
            }
            public String call(String input) { throw new AssertionError("搜索不能执行目标"); }
        };
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void actualToolsAndDispatchBoundaries(boolean builtin, @TempDir Path root) throws Exception {
        String target = builtin ? "Grep" : NAME;
        if (builtin) Files.writeString(Files.createDirectories(root.resolve(".codetui")).resolve("tools.json"),
                "{\"tools\":{\"Grep\":\"deferred\"}}");
        String entry = "toolSearchTool";
        var mapper = new ObjectMapper();
        List<List<String>> requests = new CopyOnWriteArrayList<>();
        List<String> systems = new CopyOnWriteArrayList<>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var occupied = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var queued = new java.util.concurrent.CountDownLatch(1);
        server.createContext("/chat/completions", exchange -> {
            var body = mapper.readTree(exchange.getRequestBody().readAllBytes());
            var names = new ArrayList<String>();
            for (var t : body.path("tools")) names.add(t.path("function").path("name").asString());
            if (names.contains("Skill")) systems.add(body.path("messages").get(0).path("content").asString());
            boolean search = requests.isEmpty() || requests.size() == 3;
            if (names.contains("Skill") || requests.size() >= 3) requests.add(names);
            if (builtin && requests.size() == 7) {
                occupied.countDown();
                try { release.await(10, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }
            if (builtin && requests.size() == 8) queued.countDown();
            String delta = search ? """
                    {"role":"assistant","tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"%s","arguments":"{\\"query\\":\\"demo\\"}"}}]}
                    """.formatted(entry).replace("demo", builtin ? "Grep" : "demo").strip() : "{\"role\":\"assistant\",\"content\":\"ok\"}";
            byte[] response = ("""
                    data: {"id":"x","choices":[{"index":0,"delta":%s,"finish_reason":null}],"created":1,"model":"glm-5.4","object":"chat.completion.chunk"}

                    data: {"id":"x","choices":[{"index":0,"delta":{},"finish_reason":"%s"}],"created":1,"model":"glm-5.4","object":"chat.completion.chunk"}

                    data: [DONE]

                    """).formatted(delta, search ? "tool_calls" : "stop").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        var file = Files.writeString(root.resolve("mcp.json"), """
                {"mcpServers":{"demo":{"command":"echo","enabled":false,"exposure":"deferred"},
                "secret":{"command":"echo","enabled":false,"exposure":"hidden"}}}
                """);
        if (builtin) {
            Files.writeString(Files.createDirectories(root.resolve(".codetui/presets")).resolve("teacher.md"),
                    "---\nid: teacher\nname: 教学\nmemory: {enabled: false, recall: false}\n---\n教学标记{literal}");
            new io.github.javaside.springai.codetui.agent.preset.PresetRegistry(root,root).select("teacher",true);
        }
        var listener = new SkillToggleWirePropagationTest.RecordingListener();
        var mcp = McpRegistry.initForTest(root, listener, McpConfigLoader.loadAll(null, file));
        if (!builtin) mcp.addConnectedForTest("demo", List.of(tool(NAME)));
        mcp.addConnectedForTest("secret", List.of(tool("mcp__secret__demo")));
        String home = System.setProperty("user.home", root.toString());
        server.start();
        try {
            var providers = new ProviderRegistry(List.of(new ZhipuProvider("offline", "http://127.0.0.1:" + server.getAddress().getPort())));
            var cfg = new StreamRetryConfig(StreamRetryConfig.StreamRetryMode.ALL);
            var rt = AgentTools.build(providers, root, listener, mcp, mcp.permissionEngine(), cfg);
            var agent = new CodingAgent(providers, rt.clients(), listener, "wire", new AtomicLong(),
                    rt.sessionService(), rt.manualStrategy(), rt.tokenCountEstimator(), rt.skills(), rt.skillTool(),
                    rt.sessionRepository(), rt.reloadableSkill(), rt.subagentRunner(), rt.fileExternalizer(),
                    mcp, rt.permissionEngine(), rt.visionModels(), rt.backgroundRegistry(), rt.backgroundResults(),
                    rt.interjections(), null, rt.systemPromptTokens(), cfg);
            AgentTools.wireL1(rt, agent);
            for (int i = 0; i < 2; i++) {
                agent.submit("demo");
                for (int j = 0; j < 2000 && listener.errors.isEmpty() && listener.completed.isEmpty(); j++) Thread.sleep(10);
                if (!listener.errors.isEmpty()) throw new AssertionError(listener.errors.get(0)[1]);
                assertFalse(listener.completed.isEmpty());
                listener.completed.clear();
                var stats = agent.lastToolTurn();
                assertNotNull(stats);
                assertEquals(i == 0 ? 2 : 1, stats.requests());
                assertEquals(1, stats.pool());
                assertEquals(i == 0 ? 1 : 0, stats.searches());
                assertEquals(i == 0 ? 1 : 0, stats.discovered());
                assertEquals(i == 0 ? 1 : 0, stats.loaded());
                assertEquals(0, stats.called());
            }
            assertEquals(3, requests.size());
            String system = systems.get(0);
            String instructions = system.substring(system.indexOf("工作方式："), system.indexOf("<environment_info>"));
            int estimate = rt.tokenCountEstimator().estimate(instructions);
            System.out.println("default instructions tokens=" + estimate);
            assertTrue(instructions.contains("未经用户明确要求，不向第三方发送反馈"));
            assertFalse(instructions.contains("回合永远无法完成"));
            assertTrue(instructions.contains("分批") && instructions.contains("两百行"));
            assertEquals(builtin, system.contains("教学标记{literal}"));
            assertEquals(!builtin, requests.get(0).contains("MemoryView"));
            assertEquals(!builtin, instructions.contains("conversation_search"));
            assertTrue(instructions.contains("权限引擎"));
            if (builtin) {
                assertTrue(agent.toolCosts().stream().anyMatch(c -> c.deferred() && c.source().equals("内置") && c.count() == 1));
                var child = new SubagentSpec("x", "x", "x", List.of(), List.of(), null, List.of());
                assertEquals("ok", rt.subagentRunner().run(child, "find", "grep", 1L));
                assertEquals(5, requests.size());
                for (int i = 0; i < requests.size(); i++) {
                    assertEquals(1, Collections.frequency(requests.get(i), entry));
                    assertEquals(i == 1 || i == 4 ? 1 : 0, Collections.frequency(requests.get(i), target));
                }
                Files.writeString(root.resolve(".codetui/presets/narrow.md"), "---\nid: narrow\nname: 受限\ntools: {include: [Read, Task, mcp__demo__read]}\n---\n");
                agent.presets().reload();
                long teacherTokens = agent.contextStats().systemPromptTokens();
                agent.presets().select("minimal",false);
                assertTrue(agent.contextStats().systemPromptTokens() < teacherTokens, "极简应去掉 Git、环境详情和完整任务纪律");
                agent.presets().select("narrow",false);
                var disjoint = new SubagentSpec("x", "x", "x", List.of("Write"), List.of(), null, List.of());
                assertTrue(rt.subagentRunner().effectiveTools(disjoint).isEmpty());
                assertEquals("ok", rt.subagentRunner().run(disjoint, "empty", "empty", 2L));
                assertEquals(List.of(), requests.get(5), "父子授权交集为空时不得恢复默认工具");
                var runner = rt.subagentRunner();
                runner.shutdownBackground();
                runner.enableBackground(rt.backgroundRegistry(), 1);
                try {
                    runner.runInBackground(child, "occupy", "occupy");
                    assertTrue(occupied.await(10, java.util.concurrent.TimeUnit.SECONDS));
                    assertTrue(runner.runInBackground(child,"queued", "restricted").contains("task_"));
                    mcp.addConnectedForTest("demo", List.of(tool(NAME)));
                    agent.presets().select("all",false);
                    release.countDown();
                    assertTrue(queued.await(10, java.util.concurrent.TimeUnit.SECONDS));
                    assertEquals(List.of("Read"), requests.get(7));
                    assertEquals("ok", runner.run(child, "new", "new", 3L));
                    assertTrue(requests.get(8).contains("Write"));
                    assertTrue(requests.get(8).contains(NAME), "所有模式应直接提供显式 deferred 服务");
                    assertTrue(requests.get(8).contains("Grep"), "所有模式应覆盖 tools.json 的单工具偏好");
                    assertFalse(requests.get(8).contains("mcp__secret__demo"));
                    assertFalse(agent.toolCosts().stream().anyMatch(c -> c.deferred()));
                    var all = agent.toolStatus();
                    assertEquals("工具清单 · 所有 (all)", all.get(0));
                    assertFalse(all.stream().anyMatch(line -> line.startsWith("按需工具")));
                    assertTrue(all.contains("  " + NAME + " · 预设来源配置"));
                } finally { release.countDown(); runner.shutdownBackground(); }
                agent.presets().select("minimal",false);
                agent.submit("minimal");
                for (int j = 0; j < 1000 && listener.errors.isEmpty() && listener.completed.isEmpty(); j++) Thread.sleep(10);
                assertTrue(listener.errors.isEmpty());
                assertEquals(List.of("Bash", "Edit", "Read", "Write"), requests.get(9).stream().sorted().toList());
                assertFalse(agent.toolStatus().toString().contains(entry));
                var minimal = agent.toolStatus();
                assertEquals("工具清单 · 极简 (minimal)", minimal.get(0));
                assertTrue(minimal.contains("常驻工具 (4)"));
                assertFalse(minimal.stream().anyMatch(line -> line.startsWith("按需工具")));
                assertAll(() -> assertEquals(4, minimal.stream().filter(s -> s.endsWith(" · 预设单工具配置")).count()),
                        () -> assertFalse(agent.toolStatus().toString().contains("工具检索：")),
                        () -> assertEquals("", agent.searchStatus()));
                agent.presets().select("dev",false);
                assertFalse(agent.searchStatus().isBlank());
                assertTrue(agent.toolStatus().contains("工具检索：" + agent.searchStatus()));
                agent.bindBuiltinTools(rt.builtinTools().stream().filter(t -> !t.getToolDefinition().name().equals("Skill")).toList());
                agent.submit("test", "blocked");
                assertFalse(listener.errors.isEmpty());
                return;
            }
            assertTrue(agent.toolCosts().get(2).deferred());
            assertEquals(List.of("内置", entry, "MCP demo"),
                    agent.toolCosts().stream().map(c -> c.source()).toList());
            for (int i = 0; i < 3; i++) {
                var names = requests.get(i);
                assertEquals(1, Collections.frequency(names, entry));
                assertEquals(i == 1 ? 1 : 0, Collections.frequency(names, NAME));
                assertFalse(names.contains("mcp__secret__demo"));
                assertEquals(names.size(), new HashSet<>(names).size(), names.toString());
            }
            var open = new SubagentSpec("x", "x", "x", List.of(), List.of(), null, List.of());
            assertTrue(rt.subagentRunner().effectiveSystemPrompt(open).contains("未经用户明确要求，不向第三方发送反馈"));
            assertEquals("ok", rt.subagentRunner().run(open, "demo", "find", 1L));
            assertEquals(5, requests.size());
            assertTrue(requests.get(3).contains(entry));
            assertFalse(requests.get(3).contains(NAME));
            assertEquals(1, Collections.frequency(requests.get(4), NAME));
            var named = new SubagentSpec("x", "x", "x", List.of(NAME, "mcp__secret__demo"), List.of(), null, List.of());
            assertEquals(List.of(NAME), rt.subagentRunner().effectiveTools(named).stream().map(t -> t.getToolDefinition().name()).toList());
            var deny = new SubagentSpec("x", "x", "x", List.of(), List.of(NAME), null, List.of());
            assertFalse(McpDiscoveryAdvisor.required(rt.subagentRunner().effectiveTools(deny)));
            assertEquals("ok", rt.subagentRunner().run(deny, "no tools", "deny", 2L));
            assertEquals(1, Collections.frequency(requests.get(5), entry));
            var emptySearch = rt.subagentRunner().effectiveTools(deny).stream()
                    .filter(t -> t.getToolDefinition().name().equals(entry)).findFirst().orElseThrow();
            assertEquals("[]", emptySearch.call("{\"query\":\"demo\"}"));
            var noSearch = new SubagentSpec("x", "x", "x", List.of(), List.of(entry), null, List.of());
            assertTrue(rt.subagentRunner().effectiveTools(noSearch).stream().noneMatch(t ->
                    Set.of(NAME, entry).contains(t.getToolDefinition().name())));
            assertFalse(requests.get(5).contains(NAME));
            var stale = rt.subagentRunner().effectiveTools(named).get(0);
            assertFalse(agent.toolStatus().toString().contains("mcp__secret__demo"));
            mcp.addConnectedForTest("demo", List.of(tool(NAME)));
            assertThrows(IllegalStateException.class, () -> stale.call("{}"));
            var pending = rt.subagentRunner().effectiveTools(open);
            mcp.reload(List.of());
            assertTrue(McpDiscoveryAdvisor.required(pending));
            assertEquals(1, agent.toolCosts().stream().filter(c -> c.source().equals(entry)).count());
            agent.submit("no mcp");
            for (int j = 0; j < 2000 && listener.errors.isEmpty() && listener.completed.isEmpty(); j++) Thread.sleep(10);
            assertTrue(listener.errors.isEmpty());
            assertFalse(listener.completed.isEmpty());
            assertTrue(requests.get(6).contains("Read"));
            assertEquals(1, Collections.frequency(requests.get(6), entry));
            assertTrue(agent.toolStatus().stream().anyMatch(s -> s.contains(entry)));
            assertFalse(requests.get(6).contains(NAME));
            var implicit = Files.writeString(root.resolve("implicit.json"), "{\"mcpServers\":{\"legacy\":{\"command\":\"echo\",\"enabled\":false}}}");
            mcp.reload(McpConfigLoader.loadAll(null, implicit));
            mcp.addConnectedForTest("legacy", List.of(tool("mcp__legacy__ping")));
            var initial = agent.toolStatus();
            assertEquals("工具清单 · 开发 (dev)", initial.get(0));
            assertTrue(initial.contains("按需工具 (1)"));
            assertEquals("  mcp__legacy__ping · 来源默认", initial.get(initial.indexOf("按需工具 (1)") + 1));
            assertTrue(McpDiscoveryAdvisor.required(rt.subagentRunner().effectiveTools(open)));
            agent.presets().select("dev",false);
            assertEquals(initial, agent.toolStatus(), "默认启动与显式开发模式必须一致");
            agent.presets().select("all",false);
            assertTrue(agent.toolStatus().contains("  mcp__legacy__ping · 预设来源配置"));
            assertFalse(McpDiscoveryAdvisor.required(rt.subagentRunner().effectiveTools(open)));
        } finally {
            server.stop(0);
            mcp.close();
            if (home == null) System.clearProperty("user.home"); else System.setProperty("user.home", home);
        }
    }
}
