package io.github.javaside.springai.codetui.agent;

import io.github.javaside.springai.codetui.agent.preset.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PresetTurnTest {
    @Test void instructionsFollowOnlyAvailableTools() {
        var roots = PresetLoader.roots();
        var inputs = new AgentTools.PromptInputs("environment", "dir", "git", "memory", "{project}", "");
        for (var mode : java.util.List.of("direct", "deferred", "hidden")) {
            var entries = java.util.stream.Stream.of("TodoWrite", "BraveWebSearch", "MemoryView").map(name ->
                    new io.github.javaside.springai.codetui.agent.discovery.ToolPlanner.Entry(new org.springframework.ai.tool.ToolCallback() {
                        public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
                            return org.springframework.ai.tool.definition.ToolDefinition.builder().name(name).description("test").inputSchema("{}").build();
                        }
                        public String call(String input) { throw new AssertionError(); }
                    }, io.github.javaside.springai.codetui.agent.discovery.ToolPlanner.Origin.BUILTIN,"",
                            io.github.javaside.springai.codetui.agent.discovery.ToolPlanner.Mode.AUTO)).toList();
            var plan = new io.github.javaside.springai.codetui.agent.discovery.ToolPlanner.Plan(
                    mode.equals("direct") ? entries : entries.subList(1,2),
                    mode.equals("deferred") ? entries.subList(0,1) : java.util.List.of(), java.util.List.of(),java.util.Map.of());
            var text = inputs.render(new PresetTurn(roots.get("dev"),plan), "model", "permissions");
            assertEquals(mode.equals("direct"), text.contains("任务清单纪律"));
            assertEquals(mode.equals("deferred"), text.contains("toolSearchTool 找到 TodoWrite"));
            assertFalse(text.contains("Skill"));
            assertTrue(text.contains("BraveWebSearch"));
            assertFalse(text.contains("webFetch"));
            if (mode.equals("direct")) {
                assertTrue(text.contains("MemoryView"));
                assertFalse(text.contains("\nmemory\n"));
            }
            assertTrue(text.contains("{project}"));
        }
    }
    @Test void restrictedPlanAndReadOnlyMemoryDoNotAdvertiseWrites() {
        var inputs = new AgentTools.PromptInputs("environment", "dir", "git", "MemoryCreate", "project", "");
        var plan = new io.github.javaside.springai.codetui.agent.discovery.ToolPlanner.Plan(
                java.util.List.of(),java.util.List.of(),java.util.List.of(),java.util.Map.of());
        var turn = new PresetTurn(PresetLoader.roots().get("dev"),plan);
        var text = inputs.render(turn,"model",io.github.javaside.springai.codetui.agent.prompt.PermissionModePrompt.of(
                io.github.javaside.springai.codetui.agent.permission.PermissionMode.PLAN));
        assertTrue(text.contains("计划模式"));
        assertFalse(text.contains("ExitPlanMode"));
        assertFalse(text.contains("Grep"));
        assertFalse(text.contains("MemoryCreate"));
    }
    @Test void independentMemoryControls() {
        for (boolean memory : new boolean[]{true,false}) for (boolean recall : new boolean[]{true,false}) {
            var p = PresetLoader.parse("---\nid: custom\nname: 教学\nmemory: {enabled: " + memory + ", recall: " + recall + "}\n---\n提示", PresetLoader.roots());
            assertEquals(memory,p.allows("MemoryView"));
            assertEquals(recall,p.allows("conversation_search"));
        }
    }
    @Test void inheritedRoleDoesNotChangeTools() {
        var roots = PresetLoader.roots();
        var teacher = PresetLoader.parse("---\nid: teacher\nname: 教学\n---\n先讲原理", roots);
        assertEquals(roots.get("dev").preferences(), teacher.preferences());
        assertNotEquals(roots.get("dev").instructions(),teacher.instructions());
        assertFalse(roots.get("minimal").allows("MemoryView"));
    }
}
