package io.github.javaside.springai.codetui.agent.preset;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentPresetTest {
    private AgentPreset parse(String options) {
        return PresetLoader.parse("---\nid: teacher\nname: 教学\n" + options + "\n---\n分步讲解", PresetLoader.roots());
    }
    @Test void replacesListsAndKeepsExplicitEmpty() {
        var preset = parse("extends: minimal\ntools:\n  exposure:\n    direct: [Read, Write, Edit, Bash, Grep, Glob]");
        assertEquals(6, preset.preferences().named().size());
        assertFalse(preset.memory());
        assertTrue(preset.instructions().endsWith("分步讲解"));
        assertFalse(parse("tools: {include: []}").allows("Read"));
        assertTrue(parse("").allows("Read"));
        assertFalse(parse("tools: {include: [Read, Grep], exclude: [Grep]}").allows("Grep"));
        for (var bad : List.of("id: dup", "extends: teacher", "memory: null", "skills: {ignore: true}",
                "tools: {exposure: {direct: [Read], deferred: [Read]}}"))
            assertThrows(IllegalArgumentException.class, () -> parse(bad), bad);
    }
    @Test void shipsEditableDefinitions() {
        for (String id : List.of("dev", "minimal", "all"))
            assertNotNull(getClass().getResource("/presets/" + id + ".md"), id);
    }
}
