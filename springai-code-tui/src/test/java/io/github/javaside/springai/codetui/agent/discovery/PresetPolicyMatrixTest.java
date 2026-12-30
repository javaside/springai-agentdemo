package io.github.javaside.springai.codetui.agent.discovery;

import io.github.javaside.springai.codetui.agent.preset.PresetLoader;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static io.github.javaside.springai.codetui.agent.discovery.ToolPlanner.*;
import static org.junit.jupiter.api.Assertions.*;

class PresetPolicyMatrixTest {
    private static final Map<String, io.github.javaside.springai.codetui.agent.preset.AgentPreset> ROOTS = PresetLoader.roots();

    static Stream<Arguments> cases() {
        var cases = Stream.<Arguments>builder();
        for (String id : List.of("minimal", "dev", "all"))
            for (boolean enabled : List.of(true, false))
                for (boolean allowed : List.of(true, false))
                    for (Mode rule : Mode.values())
                        for (String name : List.of("Read", "Grep", "MemoryView", "mcp__test__lookup"))
                            cases.add(Arguments.of(id, enabled, allowed, rule, name));
        return cases.build();
    }

    @ParameterizedTest @MethodSource("cases")
    void exactlyOneBucket(String id, boolean enabled, boolean allowed, Mode rule, String name) {
        var preset = ROOTS.get(id);
        boolean mcp = name.startsWith("mcp__");
        var entry = new Entry(new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name(name).description("test").inputSchema("{}").build();
            }
            public String call(String input) { throw new AssertionError("装配不得执行工具"); }
        }, mcp ? Origin.MCP : Origin.BUILTIN, mcp ? "test" : "", Mode.AUTO);
        var search = new Entry(new io.github.javaside.springai.codetui.agent.tools.RenamedToolCallback(
                entry.callback(), SEARCH, null), Origin.BUILTIN, "", Mode.AUTO);
        var scope = new Scope(n -> preset.allows(n) && (!n.equals(SEARCH) || allowed), false);
        var result = plan(List.of(entry, search), scope, new ToolSettings(enabled, "lucene", 5, Map.of(name, rule)), preset.preferences());
        boolean minimal = id.equals("minimal");
        boolean delayed = id.equals("dev") && (rule == Mode.DEFERRED || rule == Mode.AUTO && mcp);
        boolean excluded = rule == Mode.HIDDEN || minimal && !name.equals("Read")
                || delayed && (minimal || !allowed || !enabled);
        assertEquals(!minimal && allowed && enabled, result.direct().contains(search));
        assertFalse(result.candidates().contains(search));
        assertEquals(excluded, result.excluded().contains(entry));
        assertEquals(!excluded && delayed && enabled, result.candidates().contains(entry));
        assertEquals(!excluded && (!delayed || !enabled), result.direct().contains(entry));
    }

    @ParameterizedTest @ValueSource(strings = {"id: dup", "unknown: true", "extends: teacher", "memory: null",
            "memory: {enabled: 'false'}", "tools: {include: Read}", "context: {environment: bad}",
            "tools: {exposure: {direct: [Read], deferred: [Read]}}"})
    void rejectInvalidDefinition(String bad) {
        assertThrows(IllegalArgumentException.class, () -> PresetLoader.parse("---\nid: record\nname: test\n" + bad + "\n---\n", ROOTS));
    }
}
