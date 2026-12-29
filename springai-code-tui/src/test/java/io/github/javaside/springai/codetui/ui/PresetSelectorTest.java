package io.github.javaside.springai.codetui.ui;

import io.github.javaside.springai.codetui.agent.seam.SubmitHandler;
import io.github.javaside.springai.codetui.agent.preset.PresetRegistry;
import dev.tamboui.tui.event.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PresetSelectorTest {
    @Test void listsCustomAndSwitchesLocally(@TempDir Path home) throws Exception {
        Files.writeString(Files.createDirectories(home.resolve(".codetui/presets")).resolve("teacher.md"),
                "---\nid: teacher\nname: 教学\n---\n逐步解释");
        var registry = new PresetRegistry(home,home);
        var handler = new SubmitHandler() {
            public reactor.core.Disposable submit(String input) { throw new AssertionError(input); }
            public PresetRegistry presets() { return registry; }
        };
        var view = new CodeTuiView(new ConversationState(), handler, home);
        for (char c : "/preset tea".toCharArray()) view.feedKeyForTest(KeyEvent.ofChar(c));
        assertTrue(ViewScreen.of(view).contains("teacher"));
        assertEquals("dev",registry.current().id());
        view.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER));
        assertEquals("teacher",registry.current().id());
    }
}
