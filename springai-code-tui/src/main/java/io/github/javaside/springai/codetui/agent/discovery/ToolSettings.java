package io.github.javaside.springai.codetui.agent.discovery;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import io.github.javaside.springai.codetui.agent.discovery.ToolPlanner.Mode;

public record ToolSettings(boolean enabled, String strategy, int maxResults, Map<String,Mode> tools) {
    public ToolSettings {
        tools = Map.copyOf(tools);
        if (!Set.of("lucene", "vector", "hybrid").contains(strategy) || maxResults < 1)
            throw new IllegalArgumentException("无效的检索策略或返回数量");
    }
    public static ToolSettings defaults() {
        return new ToolSettings(true, "lucene", 5, Map.of());
    }
    public static ToolSettings load(Path path) throws IOException {
        return load(path, System.getenv());
    }
    public static ToolSettings load(Path path, Map<String,String> env) throws IOException {
        var mapper = new ObjectMapper();
        try {
            var root = Files.notExists(path) ? mapper.createObjectNode() : mapper.readTree(Files.readString(path));
            check(root, Set.of("tools", "toolSearch"));
            var search = root.has("toolSearch") ? root.get("toolSearch") : mapper.createObjectNode();
            check(search, Set.of("enabled", "strategy", "maxResults"));
            if (search.has("enabled") && !search.get("enabled").isBoolean()
                    || search.has("maxResults") && (!search.get("maxResults").isIntegralNumber()
                    || !search.get("maxResults").canConvertToInt())) throw new IllegalArgumentException();
            var rules = new LinkedHashMap<String,Mode>();
            if (root.has("tools")) {
                var node = root.get("tools");
                if (!node.isObject()) throw new IllegalArgumentException();
                for (var field : node.properties()) {
                    var mode = Mode.valueOf(field.getValue().asString().toUpperCase(Locale.ROOT));
                    if (mode == Mode.AUTO || field.getKey().isBlank()) throw new IllegalArgumentException();
                    rules.put(field.getKey(), mode);
                }
            }
            String strategy = search.has("strategy") ? search.get("strategy").asString() :
                    env.getOrDefault("CODETUI_TOOL_SEARCH_STRATEGY", "lucene");
            return new ToolSettings(!search.has("enabled") || search.get("enabled").asBoolean(),
                    strategy.toLowerCase(Locale.ROOT), search.has("maxResults") ? search.get("maxResults").asInt() : 5, rules);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("工具配置无效: " + path);
        }
    }
    private static void check(JsonNode node, Set<String> keys) {
        if (!node.isObject() || node.properties().stream().anyMatch(e -> !keys.contains(e.getKey())))
            throw new IllegalArgumentException();
    }
}
