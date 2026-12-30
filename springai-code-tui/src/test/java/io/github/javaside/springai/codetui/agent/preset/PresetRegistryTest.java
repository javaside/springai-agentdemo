package io.github.javaside.springai.codetui.agent.preset;

import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PresetRegistryTest {
    @Test void trustFollowsEffectivePolicyNotJavaVersion(@TempDir Path dir) throws Exception {
        var home = dir.resolve("home");
        var root = dir.resolve("repo");
        var file = Files.createDirectories(root.resolve(".codetui/presets")).resolve("review.md");
        Files.writeString(file, "---\nid: review\nname: 审查\nextends: minimal\n---\n审查变更");
        var registry = new PresetRegistry(home, root);
        registry.confirm(registry.preview("review"));
        var shown = registry.preview("review");
        var parents = new java.util.HashMap<>(PresetLoader.roots());
        var changed = PresetLoader.parse("---\nid: base\nname: 基线\nextends: minimal\nmemory: {enabled: true}\n---\n", parents);
        parents.put("minimal", changed);
        var inherited = new PresetRegistry.Definition("项目", file, PresetLoader.parse(shown.markdown(), parents), shown.markdown());
        assertNotEquals(registry.identity(shown), registry.identity(inherited), "继承的能力变更必须重新确认");
        var old = System.getProperty("java.version");
        try {
            System.setProperty("java.version", old + "-other");
            assertEquals("review", new PresetRegistry(home, root).current().id());
        } finally { System.setProperty("java.version", old); }
    }
    @Test void invalidProjectCannotBlockStartup(@TempDir Path dir) throws Exception {
        var project = dir.resolve("repo");
        Files.writeString(Files.createDirectories(project.resolve(".codetui/presets")).resolve("bad.md"), "oops");
        var registry = assertDoesNotThrow(() -> new PresetRegistry(dir, project));
        assertEquals("dev", registry.current().id());
        assertThrows(IllegalArgumentException.class, registry::reload);
    }
    @Test void selectionBoundToProjectAndContents(@TempDir Path dir) throws Exception {
        var home = dir.resolve("home");
        var root = dir.resolve("one");
        var file = Files.createDirectories(root.resolve(".codetui/presets")).resolve("project.md");
        Files.writeString(file,"---\nid: project\nname: 项目\n---\n原指令");
        var registry = new PresetRegistry(home, root);
        assertEquals("dev", registry.current().id());
        assertThrows(IllegalStateException.class, () -> registry.select("project", true));
        var preview = registry.preview("project");
        registry.confirm(preview);
        assertEquals("project", new PresetRegistry(home,root).current().id());
        var other = Files.createDirectory(dir.resolve("two"));
        assertEquals("dev", new PresetRegistry(home,other).current().id());
        Files.writeString(file,"---\nid: project\nname: 项目\n---\n新指令");
        assertThrows(IllegalStateException.class, registry::current);
        assertThrows(IllegalStateException.class, () -> registry.confirm(preview));
        registry.reload();
        assertThrows(IllegalStateException.class, registry::current);
        registry.select("minimal",true);
        Files.writeString(file,"invalid");
        assertThrows(IllegalArgumentException.class, registry::reload);
        assertEquals("minimal",registry.current().id());
    }
}
