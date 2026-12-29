package io.github.javaside.springai.codetui.agent.discovery;

import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ToolSettingsTest {
    @Test void rejectsInvalidRulesRatherThanExposingTools(@TempDir Path dir) throws Exception {
        var path = dir.resolve("tools.json");
        assertEquals(5, ToolSettings.load(path).maxResults());
        Files.writeString(path, """
            {"toolSearch":{"enabled":false,"maxResults":3},"tools":{"Grep":"hidden"}}
            """);
        var settings = ToolSettings.load(path);
        assertFalse(settings.enabled());
        assertEquals(3, settings.maxResults());
        assertEquals(ToolPlanner.Mode.HIDDEN, settings.tools().get("Grep"));
        for (String invalid : new String[]{"{\"tools\":{\"Grep\":\"oops\"}}", "{\"toolSearch\":{\"maxResults\":0}}", "{\"tool\":{}}"}) {
            Files.writeString(path, invalid);
            assertThrows(IllegalArgumentException.class, () -> ToolSettings.load(path));
        }
    }
}
