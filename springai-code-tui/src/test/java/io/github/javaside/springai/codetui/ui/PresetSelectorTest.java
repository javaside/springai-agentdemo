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
        for (char c : "/preset".toCharArray()) view.feedKeyForTest(KeyEvent.ofChar(c));
        assertTrue(ViewScreen.of(view).contains("当前：开发 (dev)"));
        view.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER));
        assertTrue(ViewScreen.of(view).contains("❯ /preset dev [当前]"));
        for (char c : "tea".toCharArray()) view.feedKeyForTest(KeyEvent.ofChar(c));
        assertTrue(ViewScreen.of(view).contains("teacher"));
        assertEquals("dev",registry.current().id());
        view.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER));
        assertEquals("teacher",registry.current().id());
        for (char c : "/preset ".toCharArray()) view.feedKeyForTest(KeyEvent.ofChar(c));
        assertTrue(ViewScreen.of(view).contains("❯ /preset teacher [当前]"));
        view.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER));
        assertEquals("teacher", registry.current().id());
        for (char c : "/preset".toCharArray()) view.feedKeyForTest(KeyEvent.ofChar(c));
        view.feedKeyForTest(KeyEvent.ofKey(KeyCode.TAB));
        assertTrue(ViewScreen.of(view).contains("❯ /preset teacher [当前]"));
        view.feedKeyForTest(KeyEvent.ofKey(KeyCode.DOWN));
        assertTrue(ViewScreen.of(view).contains("❯ /preset minimal"));
        var screen = ViewScreen.of(view);
        assertEquals(1, screen.lines().filter(line -> line.contains("[当前]")).count());
        assertTrue(screen.lines().anyMatch(line -> line.contains("/preset teacher") && line.contains("[当前]")));
    }
}
