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
    public String template(String source) {
        Set<String> available = new HashSet<>();
        plan.direct().forEach(e -> available.add(e.name()));
        plan.candidates().forEach(e -> available.add(e.name()));
        if (!preset.memory() || !available.contains("MemoryView")) source = source.replace("{AUTO_MEMORY}", "");
        if (!preset.gitStatus()) source = source.replace("<git_status>\n{GIT_STATUS}\n</git_status>", "");
        if (!preset.environment().equals("full")) source = source.replace("{ENVIRONMENT_INFO}",
                preset.environment().equals("brief") ? "{PRESET_DIRECTORY}" : "");
        if (!available.contains("TodoWrite")) source = source.replace("{TODO_DISCIPLINE}", "");
        else if (plan.candidates().stream().anyMatch(e -> e.name().equals("TodoWrite")))
            source = source.replace("{TODO_DISCIPLINE}", "- 多步任务先通过 toolSearchTool 找到 TodoWrite，再使用任务清单。");
        if (!available.contains("Skill")) source = source.replaceAll("(?m)^- 每次动手改代码.*\\n(?:  .*\\n)*", "");
        if (available.stream().noneMatch(n -> n.endsWith("WebSearch"))) source = source.replace("{WEB_SEARCH_GUIDE}", "");
        var filtered = source.lines().filter(line -> {
            if (!line.startsWith("- ")) return true;
            for (String name : List.of("conversation_search","Grep","Glob","WebFetch","AskUserQuestionTool","Write","Edit"))
                if (line.contains(name) && !available.contains(name)) return false;
            return true;
        }).collect(Collectors.joining("\n"));
        return filtered + "\n{PRESET_ROLE}\n";
    }
}
