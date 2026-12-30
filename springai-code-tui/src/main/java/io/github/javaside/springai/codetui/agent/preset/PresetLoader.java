package io.github.javaside.springai.codetui.agent.preset;

import io.github.javaside.springai.codetui.agent.discovery.ToolPlanner.*;
import io.github.javaside.springai.codetui.agent.preset.AgentPreset.Selection;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class PresetLoader {
    private PresetLoader() {}
    private static final LoadSettings YAML = LoadSettings.builder().setAllowDuplicateKeys(false)
            .setMaxAliasesForCollections(0).setCodePointLimit(65536).build();
    private static final Selection ALL = new Selection(true, Optional.empty());

    public static Map<String,AgentPreset> roots() {
        var result = new LinkedHashMap<String,AgentPreset>();
        for (String id : List.of("minimal", "dev", "all")) {
            try (var stream = PresetLoader.class.getResourceAsStream("/presets/" + id + ".md")) {
                if (stream == null) throw new IllegalStateException("缺少内置预设 " + id);
                var preset = decode(new String(stream.readAllBytes(), StandardCharsets.UTF_8), Map.of(), true);
                if (!id.equals(preset.id())) throw new IllegalStateException("内置预设 ID 不匹配");
                result.put(id, preset);
            } catch (IOException ex) { throw new UncheckedIOException(ex); }
        }
        return Map.copyOf(result);
    }
    public static AgentPreset parse(String markdown, Map<String,AgentPreset> roots) {
        return decode(markdown, roots, false);
    }
    private static AgentPreset decode(String text, Map<String,AgentPreset> roots, boolean builtin) {
        var parts = text.replace("\r\n", "\n").split("(?m)^---[ \\t]*(?:\\n|$)", 3);
        if (parts.length != 3 || !parts[0].isBlank()) throw invalid("Front Matter");
        Object header;
        try { header = new Load(YAML).loadFromString(parts[1]); }
        catch (RuntimeException ex) { throw invalid("YAML 格式或重复键"); }
        var h = fields(header, "id", "name", "description", "order", "extends", "context", "memory", "tools", "skills", "subagents");
        String id = value(h, "id", "");
        String name = value(h, "name", "");
        if (!id.matches("[a-z][a-z0-9-]*") || name.isBlank()) throw invalid("id/name");
        var parent = roots.get(value(h, "extends", "dev"));
        if (builtin ? h.containsKey("extends") : parent == null) throw invalid("extends");
        var context = fields(h.getOrDefault("context", Map.of()), "environment", "gitStatus");
        var memory = fields(h.getOrDefault("memory", Map.of()), "enabled", "recall");
        var tools = fields(h.getOrDefault("tools", Map.of()), "include", "exclude", "exposure");
        var exposure = fields(tools.getOrDefault("exposure", Map.of()), "builtin", "mcp", "extension", "direct", "deferred");
        var sources = new EnumMap<Origin,Mode>(Origin.class);
        var named = new LinkedHashMap<String,Mode>();
        if (parent != null) {
            sources.putAll(parent.preferences().sources());
            named.putAll(parent.preferences().named());
        }
        for (var origin : Origin.values()) {
            String key = origin.name().toLowerCase(Locale.ROOT);
            if (!exposure.containsKey(key)) continue;
            sources.put(origin, switch (value(exposure, key, "")) {
                case "direct" -> Mode.DIRECT;
                case "deferred" -> Mode.DEFERRED;
                default -> throw invalid(key);
            });
        }
        named.values().removeIf(mode -> exposure.containsKey(mode.name().toLowerCase(Locale.ROOT)));
        for (var mode : List.of(Mode.DIRECT, Mode.DEFERRED)) {
            for (String tool : names(exposure, mode.name().toLowerCase(Locale.ROOT)).orElse(Set.of()))
                if (named.putIfAbsent(tool, mode) != null) throw invalid("tools.exposure 加载规则冲突");
        }
        String environment = value(context, "environment", builtin ? "full" : parent.environment());
        if (!Set.of("full", "brief", "off").contains(environment)) throw invalid("context.environment");
        return new AgentPreset(id, name, value(h,"description",""), value(h,"order",100),
                ((builtin ? "" : parent.instructions()) + "\n" + parts[2]).strip(), environment,
                value(context,"gitStatus",builtin || parent.gitStatus()), value(memory,"enabled",builtin || parent.memory()),
                value(memory,"recall",builtin || parent.recall()), selection(h,"skills",builtin ? ALL : parent.skills()),
                selection(h,"subagents",builtin ? ALL : parent.subagents()),
                new Selection(true, names(tools,"include").or(() -> builtin ? Optional.empty() : parent.tools().include())),
                names(tools,"exclude").orElseGet(() -> builtin ? Set.of() : parent.exclude()), new Preferences(sources,named));
    }
    private static Selection selection(Map<String,Object> header, String key, Selection base) {
        var section = fields(header.getOrDefault(key,Map.of()), "enabled", "include");
        return new Selection(value(section,"enabled",base.enabled()), names(section,"include").or(base::include));
    }
    private static Map<String,Object> fields(Object raw, String... keys) {
        if (!(raw instanceof Map<?,?> map)) throw invalid(String.join("/",keys));
        var result = new HashMap<String,Object>();
        var valid = Set.of(keys);
        map.forEach((k,v) -> {
            if (!(k instanceof String key) || !valid.contains(key) || v == null) throw invalid(String.valueOf(k));
            result.put(key,v);
        });
        return result;
    }
    @SuppressWarnings("unchecked")
    private static <T> T value(Map<String,Object> data, String key, T fallback) {
        var raw = data.getOrDefault(key, fallback);
        if (!fallback.getClass().isInstance(raw)) throw invalid(key);
        return (T) raw;
    }
    private static Optional<Set<String>> names(Map<String,Object> data, String key) {
        if (!data.containsKey(key)) return Optional.empty();
        if (!(data.get(key) instanceof List<?> values)) throw invalid(key);
        Set<String> result = new LinkedHashSet<>();
        for (var item : values) {
            if (!(item instanceof String s) || s.isBlank() || !result.add(s)) throw invalid(key);
        }
        return Optional.of(Set.copyOf(result));
    }
    private static IllegalArgumentException invalid(String key) {
        return new IllegalArgumentException("预设字段无效：" + key);
    }
}
