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
    private final UnaryOperator<ToolCallback> decorator;

    List<ToolCallback> candidates() {
        return groups.values().stream().flatMap(List::stream).toList();
    }

    ToolCallback decorateSearch(ToolCallback callback) { return decorator.apply(callback); }
    private final Map<String, List<ToolCallback>> groups;
    private final Set<ToolCallback> selected = new LinkedHashSet<>();
    private static final ToolDefinition DEFINITION = DefaultToolDefinition.builder().name("ToolSearch")
            .description("按服务名、工具名或说明搜索延迟加载的 MCP 工具。命中后下一次请求按原名调用。")
            .inputSchema("""
                    {"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}
                    """).build();

    ToolSearch(Map<String, List<ToolCallback>> groups, UnaryOperator<ToolCallback> decorator) {
        this.groups = groups;
        this.decorator = decorator;
        decorated = decorator.apply(new ToolCallback() {
            public ToolDefinition getToolDefinition() { return DEFINITION; }
            public String call(String input) { return search(input); }
        });
    }
    /** 只为本地估算提供定义，不持有任何候选或派发状态。 */
    public static ToolDefinition definition() { return DEFINITION; }
    public ToolDefinition getToolDefinition() { return DEFINITION; }
    public String call(String input) { return decorated.call(input); }
    public String call(String input, ToolContext context) { return decorated.call(input, context); }
    private static final tools.jackson.databind.ObjectMapper JSON = new tools.jackson.databind.ObjectMapper();

    private synchronized String search(String input) {
        String query;
        try {
            var node = JSON.readTree(input).path("query");
            if (!node.isString()) return "[]";
            query = node.asString().strip().toLowerCase(Locale.ROOT);
        } catch (tools.jackson.core.JacksonException invalid) {
            return "请提供 JSON 字符串参数 query";
        }
        if (query.isEmpty()) return "[]";
        Map<String, ToolCallback> exact = new LinkedHashMap<>();
        Map<String, ToolCallback> partial = new LinkedHashMap<>();
        groups.forEach((server, tools) -> {
            boolean byServer = server.toLowerCase(Locale.ROOT).contains(query);
            for (var tool : tools) {
                var def = tool.getToolDefinition();
                String name = def.name().toLowerCase(Locale.ROOT);
                if (name.equals(query)) exact.putIfAbsent(def.name(), tool);
                else if (partial.size() < 5 && (byServer || name.contains(query)
                        || Objects.toString(def.description(), "").toLowerCase(Locale.ROOT).contains(query))) {
                    partial.putIfAbsent(def.name(), tool);
                }
            }
        });
        partial.forEach(exact::putIfAbsent);
        var hits = exact.keySet().stream().limit(5).toList();
        hits.forEach(name -> selected.add(exact.get(name)));
        return hits.toString();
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
