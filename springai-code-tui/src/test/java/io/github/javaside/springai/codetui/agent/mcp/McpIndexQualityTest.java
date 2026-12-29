package io.github.javaside.springai.codetui.agent.mcp;

import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.toolsearch.ToolIndex;
import org.springframework.ai.tool.toolsearch.ToolReference;
import org.springframework.ai.tool.toolsearch.ToolSearchRequest;
import org.springframework.ai.tool.toolsearch.index.lucene.LuceneToolIndex;
import org.springframework.ai.tool.toolsearch.index.regex.RegexToolIndex;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 固定 tools/list 中的注册名，不依赖用户安装的软件；中性描述只用于隔离名称检索质量。 */
class McpIndexQualityTest {
    private static final String CHROME = "mcp__chrome_devtools__";
    private static final String BROWSER = "mcp__browser_use__";
    private static final String PENCIL = "mcp__pencil__";
    private static final String SCOPE = "offline";
    private static final List<String> NEGATIVE = List.of("zzznomatch", "unicorn teleport", "submarine sonar");
    private record Query(String text, String target) { }
    private static final List<Query> ACTIONS = List.of(
            new Query("browser screenshot", BROWSER + "browser_screenshot"),
            new Query("navigate page", CHROME + "navigate_page"),
            new Query("click element", CHROME + "click"),
            new Query("list console messages", CHROME + "list_console_messages"),
            new Query("get network request", CHROME + "get_network_request"),
            new Query("take snapshot", CHROME + "take_snapshot"),
            new Query("upload file", CHROME + "upload_file"),
            new Query("get app state", PENCIL + "get_app_state"));

    private static void add(List<Query> queries, String prefix, String names) {
        for (String name : names.strip().split("\\s+")) queries.add(new Query(name, prefix + name));
    }

    private static List<Query> names() {
        List<Query> queries = new ArrayList<>();
        add(queries, CHROME, """
                click close_page drag emulate evaluate_script fill fill_form get_console_message get_css_styles
                get_devtools_comments get_network_request handle_dialog hover lighthouse_audit list_console_messages
                list_network_requests list_pages navigate_page new_page open_devtools performance_analyze_custom_track
                performance_analyze_insight performance_start_trace performance_stop_trace press_key resize_page
                resolve_devtools_comment reveal_in_devtools screencast_start screencast_stop select_page set_logpoints
                take_heapsnapshot take_screenshot take_snapshot type_text upload_file wait_for
                """);
        add(queries, PENCIL, "browser execute get_app_state get_style read_skill");
        add(queries, BROWSER, "browser_exec browser_screenshot browser_login browser_feedback");
        return queries;
    }

    private static List<String> find(ToolIndex index, String text) {
        return index.search(new ToolSearchRequest(SCOPE, text, 5, null)).toolReferences().stream()
                .map(ToolReference::toolName).toList();
    }

    private record Score(int first, int five) { }
    private static Score measure(ToolIndex index, List<Query> queries) {
        int first = 0, five = 0;
        for (Query q : queries) {
            var hits = find(index, q.text());
            int rank = hits.indexOf(q.target());
            if (rank == 0) first++;
            if (rank >= 0 && rank < 5) five++;
        }
        return new Score(first, five);
    }

    @Test void compareOfficialIndexes() throws Exception {
        var names = names();
        assertEquals(47, names.stream().map(Query::target).distinct().count());
        var docs = names.stream().map(q -> new ToolReference(q.target(), null, "demo")).toList();
        for (ToolIndex index : List.of(new RegexToolIndex(), new LuceneToolIndex(), new McpDiscoveryAdvisor.Names())) {
            try {
                index.indexTools(SCOPE, docs);
                var shortScores = measure(index, names);
                var actionScores = measure(index, ACTIONS);
                long falseHits = NEGATIVE.stream().filter(q -> !find(index, q).isEmpty()).count();
                long[] timings = new long[200];
                for (int i = 0; i < timings.length; i++) {
                    String query = ACTIONS.get(i % ACTIONS.size()).text();
                    long start = System.nanoTime();
                    find(index, query);
                    timings[i] = System.nanoTime() - start;
                }
                Arrays.sort(timings);
                System.out.printf("MCP quality %s short=%s actions=%s falseHits=%d p95=%d us%n",
                        index.getClass().getSimpleName(), shortScores, actionScores, falseHits, timings[189] / 1000);
                if (index instanceof McpDiscoveryAdvisor.Names) {
                    assertEquals(new Score(47, 47), shortScores);
                    assertEquals(new Score(8, 8), actionScores);
                    assertEquals(0, falseHits);
                    for (var q : names) assertEquals(List.of(q.target()), find(index, q.target()));
                }
            } finally {
                index.clearIndex(SCOPE);
                if (index instanceof AutoCloseable closeable) closeable.close();
            }
        }
    }

    @Test void serviceLookupMustNotReturnUnrelatedServers() {
        var index = new McpDiscoveryAdvisor.Names();
        try {
            index.indexTools(SCOPE, names().stream().map(q -> new ToolReference(q.target(), null,
                    q.target().startsWith(BROWSER) ? "demo" : "use browser tools for testing")).toList());
            var browserTools = names().stream().map(Query::target).filter(n -> n.startsWith(BROWSER)).toList();
            for (var alias : List.of("browser-use", "browser_use", "Browser Use")) {
                var hits = find(index, alias);
                assertEquals(Set.copyOf(browserTools), Set.copyOf(hits), alias);
            }
            assertEquals(List.of(BROWSER + "browser_screenshot"), find(index, BROWSER + "browser_screenshot"));
        } finally { index.clearIndex(SCOPE); }
    }

    @Test void fullNameIsCaseSensitiveRegardlessOfRegistrationOrder() {
        String lower = McpClientManager.prefixedName("doc", "get");
        String upper = McpClientManager.prefixedName("doc", "GET");
        var index = new McpDiscoveryAdvisor.Names();
        try {
            for (var order : List.of(List.of(lower, upper), List.of(upper, lower))) {
                index.indexTools(SCOPE, order.stream().map(n -> new ToolReference(n, null, "neutral")).toList());
                for (var name : order) assertEquals(List.of(name), find(index, name));
            }
        } finally { index.clearIndex(SCOPE); }
    }

    @Test void servicePrefixDoesNotIncludeNestedService() {
        var index = new McpDiscoveryAdvisor.Names();
        try {
            index.indexTools(SCOPE, List.of(new ToolReference("mcp__doc__get", null, "neutral"),
                    new ToolReference("mcp__doc__GET", null, "neutral"),
                    new ToolReference("mcp__doc__archive__read", null, "neutral")));
            assertEquals(Set.of("mcp__doc__get", "mcp__doc__GET"), Set.copyOf(find(index, "doc")));
        } finally { index.clearIndex(SCOPE); }
    }

    @Test void dottedServiceMatchesOriginalAndFormattedNames() {
        var index = new McpDiscoveryAdvisor.Names();
        String name = McpClientManager.prefixedName("git.tools", "list");
        try {
            index.indexTools(SCOPE, List.of(new ToolReference(name, null, "neutral"),
                    new ToolReference("mcp__other__git", null, "neutral")));
            for (var query : List.of("git.tools", "gittools")) assertEquals(List.of(name), find(index, query));
        } finally { index.clearIndex(SCOPE); }
    }

    @Test void actualDispatchPreservesDoubleUnderscoresInBothSegments(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var file = java.nio.file.Files.writeString(root.resolve("mcp.json"), """
                {"mcpServers":{"doc":{"command":"echo","enabled":false,"exposure":"deferred"},
                "doc__archive":{"command":"echo","enabled":false,"exposure":"deferred"},
                "git.tools":{"command":"echo","enabled":false,"exposure":"deferred"}}}
                """);
        var reg = McpRegistry.initForTest(root, new io.github.javaside.springai.codetui.agent.seam.StubListener(),
                McpConfigLoader.loadAll(null, file));
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var doc = ToolSearchLoopTest.target(McpClientManager.prefixedName("doc", "archive__write"), calls);
        var archive = ToolSearchLoopTest.target(McpClientManager.prefixedName("doc__archive", "read"), calls);
        var git = ToolSearchLoopTest.target(McpClientManager.prefixedName("git.tools", "list"), calls);
        try {
            reg.addConnectedForTest("doc", List.of(doc));
            reg.addConnectedForTest("doc__archive", List.of(archive));
            reg.addConnectedForTest("git.tools", List.of(git));
            var snapshot = reg.toolsForDispatch(n -> true, false).get(0);
            for (boolean stream : List.of(false, true)) {
                assertEquals(List.of(doc), ToolSearchLoopTest.discover(reg.discovery(), snapshot, "doc", stream));
                assertEquals(List.of(archive), ToolSearchLoopTest.discover(reg.discovery(), snapshot, "doc__archive", stream));
                assertEquals(List.of(git), ToolSearchLoopTest.discover(reg.discovery(), snapshot, "git.tools", stream));
            }
            assertEquals(0, calls.get());
        } finally { reg.close(); }
    }

    @Test void identicalOperationsAndExplicitService() {
        var index = new McpDiscoveryAdvisor.Names();
        String first = "mcp__gitlab__search";
        String second = "mcp__github__search";
        try {
            index.indexTools(SCOPE, List.of(new ToolReference(first, null, "search repositories"),
                    new ToolReference(second, null, "search repositories")));
            assertEquals(Set.of(first, second), Set.copyOf(find(index, "search")));
            assertEquals(second, find(index, "github search").get(0));
            assertEquals(first, find(index, "gitlab search").get(0));
            assertEquals(List.of(second), find(index, second));
            String serviceTool = "mcp__search__list";
            index.indexTool(SCOPE, new ToolReference(serviceTool, null, "list documents"));
            assertEquals(List.of(serviceTool), find(index, "search"));
            assertEquals(List.of(second), find(index, second));
        } finally { index.clearIndex(SCOPE); }
    }
}
