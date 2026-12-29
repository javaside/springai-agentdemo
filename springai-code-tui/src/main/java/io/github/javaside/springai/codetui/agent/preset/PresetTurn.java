package io.github.javaside.springai.codetui.agent.preset;

import io.github.javaside.springai.codetui.agent.discovery.ToolPlanner;
import java.util.*;
import java.util.stream.Collectors;

/** 只裁剪框架模板，角色和项目正文作为参数在选择能力之后注入。 */
public record PresetTurn(AgentPreset preset, ToolPlanner.Plan plan) {
    public static java.util.List<org.springframework.ai.tool.ToolCallback> scopeSkills(
            AgentPreset preset, java.util.List<org.springframework.ai.tool.ToolCallback> tools) {
        if (preset.skills().include().isEmpty()) return tools;
        return tools.stream().map(t -> t.getToolDefinition().name().equals("Skill") ? restrictedSkill(t, preset.skills()) : t).toList();
    }
    private static org.springframework.ai.tool.ToolCallback restrictedSkill(org.springframework.ai.tool.ToolCallback tool,
                                                                         AgentPreset.Selection allowed) {
        return new org.springframework.ai.tool.ToolCallback() {
            public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
                return org.springframework.ai.tool.definition.ToolDefinition.builder().name("Skill")
                        .description("按名称加载本预设允许的技能：" + String.join(", ", new TreeSet<>(allowed.include().orElseThrow())))
                        .inputSchema(tool.getToolDefinition().inputSchema()).build();
            }
            public String call(String input) { return call(input, null); }
            public String call(String input, org.springframework.ai.chat.model.ToolContext ctx) {
                var command = new tools.jackson.databind.ObjectMapper().readTree(input).path("command");
                if (!command.isString() || !allowed.permits(command.asString())) return "当前预设未启用该技能";
                return ctx == null ? tool.call(input) : tool.call(input, ctx);
            }
        };
    }
    public boolean hasSkillTool() {
        return java.util.stream.Stream.concat(plan.direct().stream(), plan.candidates().stream())
                .anyMatch(entry -> entry.name().equals("Skill"));
    }
    public boolean available(String name) {
        return plan.direct().stream().anyMatch(e -> e.name().equals(name)) || deferred(name);
    }
    public boolean deferred(String name) {
        return plan.candidates().stream().anyMatch(e -> e.name().equals(name));
    }
}
