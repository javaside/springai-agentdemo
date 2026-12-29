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
    private final Map<String,String> env;
    private final Preferences defaults;

    public ToolDispatch(Path root, McpRegistry mcp, PermissionEngine engine, AgentListener listener, HookRegistry hooks) {
        this.root = root;
        this.mcp = mcp;
        this.engine = engine;
        this.listener = listener;
        this.hooks = hooks;
        var file = Path.of(System.getProperty("user.home"), ".codetui", "tools.json");
        try { settings = ToolSettings.load(file); }
        catch (IOException e) { throw new UncheckedIOException(e); }
        var config = new HashMap<>(System.getenv());
        config.put("CODETUI_TOOL_SEARCH_STRATEGY", settings.strategy());
        env = Map.copyOf(config);
        // 未选择加载策略的旧用户保持原行为，显式使用新配置后按来源默认值解析。
        defaults = new Preferences(java.nio.file.Files.notExists(file) ? Map.of(Origin.MCP, Mode.DIRECT) : Map.of(), Map.of());
    }
    public Plan resolve(List<ToolCallback> tools, Predicate<String> allowed, boolean named) {
        return resolve(tools, allowed, named, defaults);
    }
    public Plan resolve(List<ToolCallback> tools, Predicate<String> allowed, boolean named, Preferences preferences) {
        var entries = new ArrayList<Entry>();
        for (var tool : tools) entries.add(new Entry(tool, Origin.BUILTIN, "", Mode.AUTO));
        if (mcp != null) for (var group : mcp.toolGroups()) {
            for (var tool : group.tools()) entries.add(new Entry(tool, Origin.MCP, group.name(), Mode.valueOf(group.exposure().name())));
        }
        var denied = engine.effectiveRules().stream().filter(r -> r.behavior() == PermissionBehavior.DENY && r.pattern() == null).toList();
        return plan(entries, new Scope(allowed.and(n -> denied.stream().noneMatch(r -> r.matches(n, "", false, root))), named), settings, preferences);
    }
    public McpDiscoveryAdvisor advisor() {
        return McpDiscoveryAdvisor.create(env, settings.maxResults());
    }
    public List<ToolCallback> callbacks(Plan plan) {
        List<ToolCallback> result = new ArrayList<>();
        for (var entry : plan.direct()) result.add(entry.callback());
        if (!plan.candidates().isEmpty()) {
            Map<String,String> owners = new HashMap<>();
            for (var entry : plan.candidates()) owners.put(entry.name(), entry.owner());
            try (var definition = advisor()) {
                result.add(definition.deferred(plan.candidates().stream().map(Entry::callback).toList(), owners,
                        raw -> new PermissionCallback(new ToolEventCallback(raw, listener, null, hooks), engine, listener)));
            }
        }
        return List.copyOf(result);
    }
}
