package io.github.javaside.springai.codetui.agent.preset;

import java.io.*;
import java.nio.file.*;
import java.util.*;

public final class PresetRegistry {
    public record Definition(String source, Path path, AgentPreset preset, String markdown) {
        public boolean project() { return source.equals("项目"); }
    }
    private final Path home, root;
    private final Map<String,AgentPreset> roots = PresetLoader.roots();
    private Map<String,Definition> definitions;
    private String selected = "dev";
    private boolean explicit;
    public synchronized boolean explicitSelection() { return explicit || saved.containsKey("default") || saved.containsKey(projectKey()); }
    private String expected = "内置:dev";
    private final Properties saved = new Properties();
    private Path state() { return home.resolve(".codetui/preset-selection.properties"); }
    private String projectKey() { return "project:" + root; }
    private static final tools.jackson.databind.ObjectMapper JSON = new tools.jackson.databind.ObjectMapper();

    private static List<?> selection(AgentPreset.Selection selection) {
        return List.of(selection.enabled(), selection.include().isPresent(),
                new TreeSet<>(selection.include().orElse(Set.of())));
    }

    String identity(Definition d) {
        String id = d.source + ":" + d.preset.id();
        if (d.path == null) return id;
        if (!d.project()) return id + ":" + d.path;
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            // 项目文件不变时，内置父项也可能改变有效能力。排序消除 JVM 间集合迭代顺序差异。
            var p = d.preset;
            var data = List.of("preset-v2", root.toString(), d.path.toString(), d.markdown, p.id(), p.name(),
                    p.description(), p.order(), p.instructions(), p.environment(), p.gitStatus(), p.memory(), p.recall(),
                    selection(p.skills()), selection(p.subagents()), selection(p.tools()), new TreeSet<>(p.exclude()),
                    new TreeMap<>(p.preferences().sources()), new TreeMap<>(p.preferences().named()));
            return id + ":" + HexFormat.of().formatHex(digest.digest(JSON.writeValueAsBytes(data)));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    public PresetRegistry(Path home, Path root) {
        this.home = home.toAbsolutePath().normalize();
        this.root = root.toAbsolutePath().normalize();
        reload();
        if (Files.isRegularFile(state())) {
            try (var input = Files.newInputStream(state())) { saved.load(input); }
            catch (IOException ex) { throw new UncheckedIOException(ex); }
            expected = saved.getProperty(projectKey(), saved.getProperty("default", expected));
            selected = expected.split(":", 3)[1];
        }
    }
    public synchronized void reload() {
        var next = new LinkedHashMap<String,Definition>();
        roots.forEach((id,p) -> next.put(id,new Definition("内置", null,p,"")));
        scan(next, home.resolve(".codetui/presets"), "用户");
        Path project = root.resolve(".codetui/presets");
        if (!root.equals(home)) scan(next, project,"项目");
        definitions = Map.copyOf(next);
    }
    private void scan(Map<String,Definition> target, Path dir, String source) {
        if (!Files.isDirectory(dir)) return;
        try (var paths = Files.list(dir)) {
            for (var path : paths.filter(p -> p.toString().endsWith(".md")).sorted().toList()) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue;
                try {
                    var text = Files.readString(path);
                    var p = PresetLoader.parse(text, roots);
                    if (target.putIfAbsent(p.id(), new Definition(source,path,p,text)) != null)
                        throw new IllegalArgumentException("重复 ID " + p.id());
                } catch (IllegalArgumentException | IOException ex) {
                    if (definitions != null) throw new IllegalArgumentException(path + ": " + ex.getMessage());
                    System.err.println("忽略无效预设：" + path.toString().replaceAll("\\p{Cntrl}", " "));
                }
            }
        } catch (IOException ex) { throw new UncheckedIOException(ex); }
    }
    public synchronized List<Definition> list() {
        return definitions.values().stream().sorted(Comparator.comparingInt((Definition d) -> List.of("内置","用户","项目").indexOf(d.source()))
                .thenComparingInt(d -> d.preset.order()).thenComparing(d -> d.preset.id())).toList();
    }
    public synchronized Definition preview(String id) {
        var d = definitions.get(id);
        if (d == null) throw new IllegalArgumentException("未知 Agent 预设：" + id);
        return d;
    }
    private void verify(Definition d) {
        if (!d.project()) return;
        try {
            if (Files.isRegularFile(d.path, LinkOption.NOFOLLOW_LINKS) && Files.readString(d.path).equals(d.markdown)) return;
        } catch (IOException ex) { throw new IllegalStateException("无法读取项目预设，请重新选择", ex); }
        throw new IllegalStateException("项目预设已变化，请 /reload 后重新确认");
    }
    /** 仅用于界面渲染，不读磁盘；派发仍须通过 current() 的内容校验。 */
    public synchronized boolean selectedAllows(String name) {
        var definition = definitions.get(selected);
        return definition != null && definition.preset().allows(name);
    }

    public synchronized AgentPreset current() {
        var d = preview(selected);
        if (!expected.equals(identity(d))) throw new IllegalStateException("预设已变化，请用 /preset 重新选择");
        verify(d);
        if (!explicitSelection()) {
            var p = d.preset;
            return new AgentPreset(p.id(),p.name(),p.description(),p.order(),p.instructions(),p.environment(),
                    p.gitStatus(),p.memory(),p.recall(),p.skills(),p.subagents(),p.tools(),p.exclude(),
                    new io.github.javaside.springai.codetui.agent.discovery.ToolPlanner.Preferences(Map.of(),Map.of()));
        }
        return d.preset;
    }
    public synchronized void select(String id, boolean persist) {
        var d = preview(id);
        if (d.project() && !identity(d).equals(saved.getProperty(projectKey())))
            throw new IllegalStateException("项目预设需要先确认");
        activate(d, persist);
    }
    public synchronized void confirm(Definition shown) {
        if (!shown.equals(preview(shown.preset.id()))) throw new IllegalStateException("预设已变化，请重新预览");
        activate(shown, true);
    }
    private void activate(Definition d, boolean persist) {
        verify(d);
        String key = identity(d);
        if (persist) {
            var next = new Properties();
            next.putAll(saved);
            if (d.project()) next.setProperty(projectKey(),key);
            else {
                next.remove(projectKey());
                next.setProperty("default",key);
            }
            try {
                var temp = Files.createTempFile(Files.createDirectories(state().getParent()), "selection-", ".tmp");
                try {
                    try (var out = Files.newOutputStream(temp)) { next.store(out,null); }
                    Files.move(temp,state(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
                } finally { Files.deleteIfExists(temp); }
                saved.clear();
                saved.putAll(next);
            } catch (IOException ex) { throw new UncheckedIOException(ex); }
        }
        explicit = true;
        selected = d.preset.id();
        expected = key;
    }
}
