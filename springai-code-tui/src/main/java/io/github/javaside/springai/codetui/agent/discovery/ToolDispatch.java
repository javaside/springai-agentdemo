package io.github.javaside.springai.codetui.agent.discovery;

import io.github.javaside.springai.codetui.agent.hooks.HookRegistry;
import io.github.javaside.springai.codetui.agent.mcp.McpDiscoveryAdvisor;
import io.github.javaside.springai.codetui.agent.mcp.McpRegistry;
import io.github.javaside.springai.codetui.agent.permission.*;
import io.github.javaside.springai.codetui.agent.seam.AgentListener;
import io.github.javaside.springai.codetui.agent.tools.PermissionCallback;
import io.github.javaside.springai.codetui.agent.tools.ToolEventCallback;
import org.springframework.ai.tool.ToolCallback;
import java.io.*;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Predicate;
import static io.github.javaside.springai.codetui.agent.discovery.ToolPlanner.*;

/** 各派发共享配置，不共享可见集合或检索索引。 */
public final class ToolDispatch {
    private final Path root;
    private final McpRegistry mcp;
    private final PermissionEngine engine;
    private final AgentListener listener;
    private final HookRegistry hooks;
    private final ToolSettings settings;
    private final McpDiscoveryAdvisor.Factory discovery;
    private final ToolCallback searchTool;
    private final Preferences defaults;

    public ToolDispatch(Path root, McpRegistry mcp, PermissionEngine engine, AgentListener listener, HookRegistry hooks) {
        this(root, mcp, engine, listener, hooks, Path.of(System.getProperty("user.home"), ".codetui", "tools.json"), System.getenv());
    }
    public ToolDispatch(Path root, McpRegistry mcp, PermissionEngine engine, AgentListener listener, HookRegistry hooks,
                        Path file, Map<String,String> environment) {
        this.root = root;
        this.mcp = mcp;
        this.engine = engine;
        this.listener = listener;
        this.hooks = hooks;
        try { settings = ToolSettings.load(file, environment); }
        catch (IOException e) { throw new UncheckedIOException(e); }
        var config = new HashMap<>(environment);
        config.put("CODETUI_TOOL_SEARCH_STRATEGY", settings.strategy());
        discovery = new McpDiscoveryAdvisor.Factory(settings.enabled() ? config : Map.of(), settings.maxResults());
        try (var definition = discovery.open()) { searchTool = definition.emptySearch(); }
        defaults = new Preferences(Map.of(), Map.of());
    }
    public Plan resolve(List<ToolCallback> tools, Predicate<String> allowed, boolean named) {
        return resolve(tools, allowed, named, defaults);
    }
    public Plan resolve(List<ToolCallback> tools, Predicate<String> allowed, boolean named, Preferences preferences) {
        var entries = new ArrayList<Entry>();
        for (var tool : tools) entries.add(new Entry(tool, Origin.BUILTIN, "", Mode.AUTO));
        entries.add(new Entry(new PermissionCallback(new ToolEventCallback(searchTool, listener, null, hooks), engine, listener),
                Origin.BUILTIN, "", Mode.AUTO));
        if (mcp != null) for (var group : mcp.toolGroups()) {
            for (var tool : group.tools()) entries.add(new Entry(tool, Origin.MCP, group.name(), Mode.valueOf(group.exposure().name())));
        }
        return plan(entries, new Scope(authorized(allowed), named), settings, preferences);
    }
    private Predicate<String> authorized(Predicate<String> allowed) {
        var denied = engine.effectiveRules().stream().filter(r -> r.behavior() == PermissionBehavior.DENY && r.pattern() == null).toList();
        return allowed.and(n -> denied.stream().noneMatch(r -> r.matches(n, "", false, root) || r.matches(policyName(n), "", false, root)));
    }
    public String searchStatus(Predicate<String> allowed) {
        return settings.enabled() && settings.tools().get(SEARCH) != Mode.HIDDEN && authorized(allowed).test(SEARCH)
                ? status() : "";
    }
    /** 排队时冻结可见上限；出队时只允许收窄，同名重连也不是同一个授权对象。 */
    public Plan intersect(Plan queued, Plan latest) {
        var allowed = new HashMap<String,Entry>();
        queued.direct().forEach(e -> allowed.put(e.name(), e));
        queued.candidates().forEach(e -> allowed.put(e.name(), e));
        Predicate<Entry> retained = e -> {
            var old = allowed.get(e.name());
            return old != null && old.origin() == e.origin() && old.owner().equals(e.owner())
                    && (e.origin() != Origin.MCP || old.callback() == e.callback());
        };
        var direct = latest.direct().stream().filter(retained).toList();
        var candidates = latest.candidates().stream().filter(retained).toList();
        var excluded = new ArrayList<>(latest.excluded());
        latest.direct().stream().filter(retained.negate()).forEach(excluded::add);
        latest.candidates().stream().filter(retained.negate()).forEach(excluded::add);
        return new Plan(direct, candidates, excluded, latest.reasons());
    }
    public String status() {
        return settings.enabled() ? discovery.status() + "，最多 " + settings.maxResults() + " 项" : "已关闭";
    }
    public List<String> describe(Plan plan) {
        List<String> lines = new ArrayList<>();
        if (plan.direct().stream().anyMatch(entry -> entry.name().equals(SEARCH))) {
            lines.add("工具检索：" + status());
        }
        appendGroup(lines, "常驻工具", plan.direct(), plan.reasons());
        appendGroup(lines, "按需工具", plan.candidates(), plan.reasons());
        // 仅解释搜索关闭导致的不可用项，不展示被隐藏或拒绝的工具。
        var unavailable = plan.excluded().stream()
                .filter(entry -> plan.reasons().get(entry.name()).endsWith("搜索关闭")).toList();
        appendGroup(lines, "不可用工具", unavailable, plan.reasons());
        if (lines.isEmpty()) lines.add("当前没有可用工具");
        return List.copyOf(lines);
    }

    private static void appendGroup(List<String> lines, String title, List<Entry> entries, Map<String, String> reasons) {
        if (entries.isEmpty()) return;
        lines.add(title + " (" + entries.size() + ")");
        for (var entry : entries) lines.add("  " + entry.name() + " · " + reasons.get(entry.name()));
    }
    public McpDiscoveryAdvisor advisor() {
        return discovery.open();
    }
    private boolean current(Entry entry) {
        // 同名重连后不能把旧授权转给新实例。
        return entry.origin() != Origin.MCP || mcp.toolGroups().stream().anyMatch(g ->
                g.name().equals(entry.owner()) && g.tools().stream().anyMatch(t -> t == entry.callback()));
    }
    private ToolCallback guarded(Entry entry) {
        if (entry.origin() != Origin.MCP) return entry.callback();
        if (entry.callback() instanceof PermissionCallback permission) {
            return permission.withExecutionGuard(() -> {
                if (!current(entry)) throw new IllegalStateException("MCP 工具已失效，请重新发现");
            });
        }
        return new ToolCallback() {
            private ToolCallback checked() {
                if (!current(entry)) throw new IllegalStateException("MCP 工具已失效，请重新发现");
                return entry.callback();
            }
            public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
                return entry.callback().getToolDefinition();
            }
            public String call(String input) { return checked().call(input); }
            public String call(String input, org.springframework.ai.chat.model.ToolContext ctx) {
                return checked().call(input, ctx);
            }
        };
    }
    public List<ToolCallback> callbacks(Plan plan) {
        List<ToolCallback> result = new ArrayList<>();
        for (var entry : plan.direct()) {
            if (!entry.name().equals(SEARCH) || plan.candidates().isEmpty()) {
                result.add(guarded(entry));
                continue;
            }
            Map<String,String> owners = new HashMap<>();
            for (var candidate : plan.candidates()) owners.put(candidate.name(), candidate.owner());
            try (var definition = advisor()) {
                result.add(definition.deferred(plan.candidates().stream().map(this::guarded).toList(), owners,
                        raw -> new PermissionCallback(new ToolEventCallback(raw, listener, null, hooks), engine, listener),
                        name -> plan.candidates().stream().anyMatch(e -> e.name().equals(name) && current(e))
                                && engine.effectiveRules().stream().noneMatch(r -> r.behavior() == PermissionBehavior.DENY
                                && r.pattern() == null && r.matches(name, "", false, root))));
            }
        }
        return List.copyOf(result);
    }
}
