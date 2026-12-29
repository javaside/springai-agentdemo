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
    private Plan resolve(boolean enabled, boolean allowed, boolean named, Map<String,Mode> rules) {
        return plan(List.of(grep), new Scope(n -> allowed || !n.equals("ToolSearch"), named),
                new ToolSettings(enabled, "lucene", 5, rules), minimal);
    }
    @Test void noImplicitPromotionWhenSearchDenied() {
        assertEquals(List.of(grep), resolve(true,true,false,Map.of()).candidates());
        assertEquals(List.of(grep), resolve(false,true,false,Map.of()).direct());
        assertEquals(List.of(grep), resolve(false,false,false,Map.of()).excluded());
        assertEquals(List.of(grep), resolve(false,true,false,Map.of("Grep",Mode.DEFERRED)).excluded());
        assertEquals(List.of(grep), resolve(true,false,true,Map.of()).direct());
        assertEquals(List.of(grep), resolve(true,true,true,Map.of("Grep",Mode.HIDDEN)).excluded());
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
