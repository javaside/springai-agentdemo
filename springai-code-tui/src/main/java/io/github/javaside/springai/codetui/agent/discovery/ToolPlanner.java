package io.github.javaside.springai.codetui.agent.discovery;

import java.util.*;
import java.util.function.Predicate;
import org.springframework.ai.tool.ToolCallback;

/** 只解析本次派发的可见范围，绝不执行回调。 */
public final class ToolPlanner {
    private ToolPlanner() {}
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
        boolean search = scope.allowed.test("ToolSearch");
        for (var entry : entries) {
            String name = entry.name();
            if (reasons.containsKey(name) || name.equals("ToolSearch") || name.equals("toolSearchTool")) {
                throw new IllegalArgumentException("工具注册名冲突: " + name);
            }
            Mode rule = settings.tools().getOrDefault(name, Mode.AUTO);
            if (!scope.allowed.test(name) || entry.service == Mode.HIDDEN || rule == Mode.HIDDEN) {
                excluded.add(entry);
                reasons.put(name, "能力范围或隐藏规则");
                continue;
            }
            if (scope.explicitlySelected) {
                direct.add(entry);
                reasons.put(name, "子任务明确点名");
                continue;
            }
            boolean explicit = rule != Mode.AUTO || entry.service != Mode.AUTO;
            String reason = rule != Mode.AUTO ? "单工具配置" : explicit ? "服务配置" :
                    prefs.named.containsKey(name) || prefs.sources.containsKey(entry.origin) ? "加载偏好" : "来源默认";
            if (rule == Mode.AUTO) rule = entry.service;
            if (!explicit) {
                Mode fallback = entry.origin == Origin.BUILTIN ? Mode.DIRECT : Mode.DEFERRED;
                rule = prefs.named.getOrDefault(name, prefs.sources.getOrDefault(entry.origin, fallback));
            }
            if (rule == Mode.DIRECT) direct.add(entry);
            else if (rule != Mode.DEFERRED || !search) {
                excluded.add(entry);
                reason += "，不可发现";
            } else if (settings.enabled()) deferred.add(entry);
            else {
                // 主动关闭搜索只能回退默认偏好，不能把明确延迟的工具静默暴露。
                (explicit ? excluded : direct).add(entry);
                reason += "，搜索关闭";
            }
            reasons.put(name, reason);
        }
        return new Plan(direct, deferred, excluded, reasons);
    }
}
