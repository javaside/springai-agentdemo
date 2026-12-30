package io.github.javaside.springai.codetui.agent.discovery;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import static org.junit.jupiter.api.Assertions.*;
import static io.github.javaside.springai.codetui.agent.discovery.ToolPlanner.*;

class ToolPlannerTest {
    private final Entry grep = new Entry(new ToolCallback() {
        public ToolDefinition getToolDefinition() {
            return ToolDefinition.builder().name("Grep").description("查找").inputSchema("{}").build();
        }
        public String call(String input) { throw new AssertionError(); }
    }, Origin.BUILTIN, "", Mode.AUTO);
    private final Preferences minimal = new Preferences(Map.of(), Map.of("Grep", Mode.DEFERRED));
    private final Entry search = new Entry(new io.github.javaside.springai.codetui.agent.tools.RenamedToolCallback(
            grep.callback(), SEARCH, null), Origin.BUILTIN, "", Mode.AUTO);
    @Test void noImplicitEntryAndNoSelfDiscovery() {
        var all = new Scope(n -> true, false);
        var absent = plan(List.of(grep), all, ToolSettings.defaults(), minimal);
        assertEquals(List.of(grep), absent.excluded());
        assertTrue(absent.direct().isEmpty());
        var hidden = resolve(true,true,false,Map.of(SEARCH,Mode.HIDDEN));
        assertTrue(hidden.direct().isEmpty());
        assertTrue(hidden.candidates().isEmpty());
        var selected = resolve(true,true,false,Map.of(SEARCH,Mode.DEFERRED));
        assertEquals(List.of(search),selected.direct());
        assertEquals(List.of(grep),selected.candidates());
    }
    private Plan resolve(boolean enabled, boolean allowed, boolean named, Map<String,Mode> rules) {
        return plan(List.of(grep, search), new Scope(n -> allowed || !n.equals(SEARCH), named),
                new ToolSettings(enabled, "lucene", 5, rules), minimal);
    }
    @Test void noImplicitPromotionWhenSearchDenied() {
        assertEquals(List.of(grep), resolve(true,true,false,Map.of()).candidates());
        assertTrue(resolve(false,true,false,Map.of()).direct().isEmpty());
        assertEquals(List.of(grep, search), resolve(false,false,false,Map.of()).excluded());
        assertEquals(List.of(grep, search), resolve(false,true,false,Map.of("Grep",Mode.DEFERRED)).excluded());
        assertEquals(List.of(grep), resolve(true,false,true,Map.of()).direct());
        assertEquals(List.of(grep), resolve(true,true,true,Map.of("Grep",Mode.HIDDEN)).excluded());
    }
    @Test void presetOverridesDefaultsButNeverHiddenOrDenied() {
        var scope = new Scope(n -> true, false);
        var mcp = new Entry(grep.callback(), Origin.MCP, "demo", Mode.DIRECT);
        var settings = new ToolSettings(true, "lucene", 5, Map.of("Grep", Mode.DIRECT));
        var source = new Preferences(Map.of(Origin.MCP, Mode.DEFERRED), Map.of());
        assertEquals(List.of(mcp), plan(List.of(mcp,search),scope,settings,source).candidates());
        var named = new Preferences(Map.of(Origin.MCP, Mode.DIRECT), Map.of("Grep", Mode.DEFERRED));
        assertEquals(List.of(mcp), plan(List.of(mcp,search),scope,settings,named).candidates());
        var hidden = new Entry(grep.callback(), Origin.MCP, "demo", Mode.HIDDEN);
        var direct = new Preferences(Map.of(Origin.MCP, Mode.DIRECT), Map.of());
        assertEquals(List.of(hidden), plan(List.of(hidden,search),scope,settings,direct).excluded());
        assertEquals(List.of(mcp), plan(List.of(mcp,search),new Scope(n -> !n.equals("Grep"),false),settings,direct).excluded());
    }
    @Test void emptyIntersectionIsNotAnUnrestrictedScope() {
        var none = new Scope(n -> false, true);
        var empty = plan(List.of(grep), none, ToolSettings.defaults(), minimal);
        assertTrue(empty.direct().isEmpty());
        assertTrue(empty.candidates().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> plan(List.of(grep,grep),
                new Scope(n -> true,false), ToolSettings.defaults(), minimal));
    }
}
