package io.github.javaside.springai.codetui.agent.discovery;

import java.util.*;
import java.util.function.Predicate;
import org.springframework.ai.tool.ToolCallback;

/** 只解析本次派发的可见范围，绝不执行回调。 */
public final class ToolPlanner {
    private ToolPlanner() {}
    public static final String SEARCH = "toolSearchTool";
    public static final String SEARCH_POLICY = "ToolSearch";
    public static String policyName(String name) { return SEARCH.equals(name) ? SEARCH_POLICY : name; }
    public enum Mode { AUTO, DIRECT, DEFERRED, HIDDEN }
    public enum Origin { BUILTIN, MCP, EXTENSION }
    public record Entry(ToolCallback callback, Origin origin, String owner, Mode service) {
        public String name() { return callback.getToolDefinition().name(); }
    }
    public record Scope(Predicate<String> allowed, boolean explicitlySelected) {}
    public record Preferences(Map<Origin, Mode> sources, Map<String, Mode> named) {
        public Preferences {
            sources = Map.copyOf(sources);
            named = Map.copyOf(named);
        }
    }
    public record Plan(List<Entry> direct, List<Entry> candidates, List<Entry> excluded,
                       Map<String,String> reasons) {
        public Plan {
            direct = List.copyOf(direct);
            candidates = List.copyOf(candidates);
            excluded = List.copyOf(excluded);
            reasons = Map.copyOf(reasons);
        }
    }

    public static Plan plan(List<Entry> entries, Scope scope, ToolSettings settings, Preferences prefs) {
        List<Entry> direct = new ArrayList<>(), deferred = new ArrayList<>(), excluded = new ArrayList<>();
        Map<String,String> reasons = new LinkedHashMap<>();
        // 注册与选择先于候选分组。搜索入口不能把自己放进检索池。
        boolean selected = entries.stream().anyMatch(e -> e.name().equals(SEARCH)) && scope.allowed.test(SEARCH)
                && settings.tools().get(SEARCH) != Mode.HIDDEN;
        boolean search = selected && settings.enabled();
        for (var entry : entries) {
            String name = entry.name();
            if (reasons.containsKey(name) || name.equals(SEARCH_POLICY) || name.equals(SEARCH) && entry.origin != Origin.BUILTIN) {
                throw new IllegalArgumentException("工具注册名冲突: " + name);
            }
            Mode rule = settings.tools().getOrDefault(name, Mode.AUTO);
            if (!scope.allowed.test(name) || entry.service == Mode.HIDDEN || rule == Mode.HIDDEN) {
                excluded.add(entry);
                reasons.put(name, "能力范围或隐藏规则");
                continue;
            }
            if (name.equals(SEARCH)) {
                (search ? direct : excluded).add(entry);
                reasons.put(name, search ? "内置工具" : "搜索关闭");
                continue;
            }
            if (scope.explicitlySelected) {
                direct.add(entry);
                reasons.put(name, "子任务明确点名");
                continue;
            }
            // 先收窄能力范围，再解析加载偏好。预设允许覆盖 direct/deferred，不能恢复隐藏项。
            String reason;
            if (prefs.named.containsKey(name)) {
                rule = prefs.named.get(name);
                reason = "预设单工具配置";
            } else if (prefs.sources.containsKey(entry.origin)) {
                rule = prefs.sources.get(entry.origin);
                reason = "预设来源配置";
            } else if (rule != Mode.AUTO) {
                reason = "单工具配置";
            } else if (entry.service != Mode.AUTO) {
                rule = entry.service;
                reason = "服务配置";
            } else {
                rule = entry.origin == Origin.BUILTIN ? Mode.DIRECT : Mode.DEFERRED;
                reason = "来源默认";
            }
            if (rule == Mode.DIRECT) direct.add(entry);
            else if (rule == Mode.DEFERRED && search) deferred.add(entry);
            else {
                excluded.add(entry);
                reason += settings.enabled() ? "，不可发现" : "，搜索关闭";
            }
            reasons.put(name, reason);
        }
        return new Plan(direct, deferred, excluded, reasons);
    }
}
