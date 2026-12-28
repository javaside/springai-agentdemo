package io.github.javaside.springai.codetui.agent.session;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ToolCostTest {
    @Test
    void readsCurrentDefinitionWithoutCallingTool() {
        var tool = new ToolCallback() {
            String description = "abc";
            public ToolDefinition getToolDefinition() {
                return DefaultToolDefinition.builder().name("a").description(description).inputSchema("{}").build();
            }
            public String call(String input) { throw new AssertionError(); }
        };
        assertEquals(new ToolCost("x", 1, 6), ToolCost.estimate("x", List.of(tool), String::length));
        tool.description = "abcd";
        assertEquals(new ToolCost("x", 2, 14), ToolCost.estimate("x", List.of(tool, tool), String::length));
    }
}
