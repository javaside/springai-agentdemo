package io.github.javaside.springai.codetui;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PresetArgsTest {
    @Test void acceptsOneExplicitSelection() {
        assertNull(CodeTuiApplication.presetFlagValue(new String[0]));
        assertEquals("teacher", CodeTuiApplication.presetFlagValue(new String[]{"--preset=teacher"}));
        assertEquals("all", CodeTuiApplication.presetFlagValue(new String[]{"--preset", "all"}));
        assertThrows(IllegalArgumentException.class, () -> CodeTuiApplication.presetFlagValue(new String[]{"--preset","--resume"}));
    }
}
