package io.github.javaside.springai.codetui.agent.mcp;

import java.util.*;
import java.util.function.UnaryOperator;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;

public final class ToolSearch implements ToolCallback {
    private final ToolCallback decorated;
    private final Map<String, List<ToolCallback>> groups;
    private final Set<ToolCallback> selected = new LinkedHashSet<>();
    private static final ToolDefinition DEFINITION = DefaultToolDefinition.builder().name("ToolSearch")
            .description("按服务名、工具名或说明搜索延迟加载的 MCP 工具。命中后下一次请求按原名调用。")
            .inputSchema("""
                    {"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}
                    """).build();

    ToolSearch(Map<String, List<ToolCallback>> groups, UnaryOperator<ToolCallback> decorator) {
        this.groups = groups;
        decorated = decorator.apply(new ToolCallback() {
            public ToolDefinition getToolDefinition() { return DEFINITION; }
            public String call(String input) { return search(input); }
        });
    }
    public ToolDefinition getToolDefinition() { return DEFINITION; }
    public String call(String input) { return decorated.call(input); }
    public String call(String input, ToolContext context) { return decorated.call(input, context); }
    private static final tools.jackson.databind.ObjectMapper JSON = new tools.jackson.databind.ObjectMapper();

    private synchronized String search(String input) {
        String query = JSON.readTree(input).path("query").asString("").strip();
        var matches = groups.getOrDefault(query, List.of());
        selected.addAll(matches);
        return matches.stream().map(t -> t.getToolDefinition().name()).toList().toString();
    }

    private synchronized List<ToolCallback> snapshot() { return List.copyOf(selected); }

    public static Prompt visible(Prompt prompt) {
        if (prompt == null || !(prompt.getOptions() instanceof ToolCallingChatOptions options)
                || options.getToolCallbacks() == null) return prompt;
        for (ToolCallback callback : options.getToolCallbacks()) {
            if (!(callback instanceof ToolSearch search)) continue;
            var extra = search.snapshot();
            if (extra.isEmpty()) return prompt;
            var callbacks = new ArrayList<>(options.getToolCallbacks());
            for (var tool : extra) if (!callbacks.contains(tool)) callbacks.add(tool);
            var updated = options.mutate().toolCallbacks(callbacks).build();
            return new Prompt(prompt.getInstructions(), updated);
        }
        return prompt;
    }
}
