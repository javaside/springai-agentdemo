package io.github.javaside.springai.codetui.agent;

import io.github.javaside.springai.codetui.agent.preset.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PresetTurnTest {
    @Test void independentMemoryControls() {
        for (boolean memory : new boolean[]{true,false}) for (boolean recall : new boolean[]{true,false}) {
            var p = PresetLoader.parse("---\nid: custom\nname: 教学\nmemory: {enabled: " + memory + ", recall: " + recall + "}\n---\n提示", PresetLoader.roots());
            assertEquals(memory,p.allows("MemoryView"));
            assertEquals(recall,p.allows("conversation_search"));
        }
    }
    @Test void inheritedRoleDoesNotChangeTools() {
        var roots = PresetLoader.roots();
        var teacher = PresetLoader.parse("---\nid: teacher\nname: 教学\n---\n先讲原理", roots);
        assertEquals(roots.get("dev").preferences(), teacher.preferences());
        assertNotEquals(roots.get("dev").instructions(),teacher.instructions());
        assertFalse(roots.get("minimal").allows("MemoryView"));
    }
}
