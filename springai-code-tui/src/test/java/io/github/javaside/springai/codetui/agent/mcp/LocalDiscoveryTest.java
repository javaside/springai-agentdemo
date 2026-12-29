package io.github.javaside.springai.codetui.agent.mcp;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.tool.toolsearch.ToolReference;
import org.springframework.ai.tool.toolsearch.ToolSearchRequest;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/** 只发固定夹具给回环模型，不读取用户配置，不执行真实工具。 */
@EnabledIfEnvironmentVariable(named = "CODETUI_LOCAL_DISCOVERY_TEST", matches = "1")
class LocalDiscoveryTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SHOT = "mcp__chrome_devtools__take_screenshot";
    private static final String LOG = "mcp__chrome_devtools__list_console_messages";
    private static final String FILE = "mcp__files__read";
    private static final List<ToolReference> DOCS = List.of(
            new ToolReference(SHOT, null, "Capture a screenshot of the active web page"),
            new ToolReference(LOG, null, "List JavaScript console warnings and errors"),
            new ToolReference(FILE, null, "Read source file contents"),
            new ToolReference("mcp__chrome_devtools__list_pages", null, "List open browser tabs"),
            new ToolReference("mcp__chrome_devtools__click", null, "Click a page element"),
            new ToolReference("mcp__files__write", null, "Write a local file"));
    private record Task(String query, String expected) { }
    private static final List<Task> TASKS = List.of(new Task("browser screenshot", SHOT),
            new Task("网页截图", SHOT), new Task("inspect JS errors", LOG),
            new Task("show me the program text", FILE), new Task("send a fax", "NONE"));

    @Test void completeSyntheticTasks() throws Exception {
        var http = HttpClient.newHttpClient();
        for (String strategy : List.of("lucene", "vector", "hybrid")) {
            var config = SemanticSearch.from(Map.of("CODETUI_TOOL_SEARCH_STRATEGY", strategy,
                    "CODETUI_EMBEDDING_PROVIDER", "ollama", "CODETUI_EMBEDDING_MODEL", "Qwen3-Embedding:0.6b",
                    "CODETUI_EMBEDDING_TIMEOUT_SECONDS", "90", "CODETUI_EMBEDDING_FALLBACK", "strict"));
            var index = new McpDiscoveryAdvisor.Names(config);
            int success = 0, wrong = 0, requests = 0, input = 0, output = 0;
            long start = System.nanoTime();
            for (String task : List.of("local", "single", "multi", "restricted")) {
                boolean restricted = task.equals("restricted");
                List<String> expected = switch (task) {
                    case "local" -> List.of("Read");
                    case "single" -> List.of(SHOT);
                    case "multi" -> List.of(LOG, FILE);
                    default -> List.of();
                };
                String question = switch (task) {
                    case "local" -> "Read the current Java file";
                    case "single", "restricted" -> "Capture a screenshot of the active page";
                    default -> "List JS console errors, then read source file contents using the files service";
                };
                var allowed = restricted ? List.of(DOCS.get(2)) : DOCS;
                index.indexTools(task, allowed);
                Set<String> visible = new LinkedHashSet<>();
                if (task.equals("local")) visible.add("Read");
                List<String> executed = new ArrayList<>();
                List<Object> history = new ArrayList<>();
                history.add(Map.of("role", "system", "content", "Use tools. Discover missing tools with toolSearchTool. Return the exact result codes from all required operations. If no suitable tool exists reply NONE. Never repeat a successful operation."));
                history.add(Map.of("role", "user", "content", question));
                String answer = "";
                for (int turn = 0; turn < 6; turn++) {
                    List<Object> tools = new ArrayList<>();
                    tools.add(Map.of("type", "function", "function", Map.of("name", "toolSearchTool", "description", "Discover tools by capability", "parameters", Map.of("type", "object", "properties", Map.of("query", Map.of("type", "string")), "required", List.of("query")))));
                    for (String name : visible) {
                        String description = allowed.stream().filter(d -> d.toolName().equals(name)).map(ToolReference::summary).findFirst().orElse("Read the current Java file");
                        tools.add(Map.of("type", "function", "function", Map.of("name", name, "description", description, "parameters", Map.of("type", "object", "properties", Map.of()))));
                    }
                    var body = Map.of("model", "qwen3.5:9b", "stream", false, "think", false, "tools", tools,
                            "options", Map.of("temperature", 0, "num_predict", 180, "num_ctx", 4096), "messages", history);
                    var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:11434/api/chat"))
                            .timeout(Duration.ofSeconds(120)).header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body))).build();
                    var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
                    assertEquals(200, response.statusCode());
                    var result = JSON.readTree(response.body());
                    input += result.path("prompt_eval_count").asInt();
                    output += result.path("eval_count").asInt();
                    requests++;
                    var message = result.path("message");
                    history.add(message);
                    var calls = message.path("tool_calls");
                    if (!calls.isArray() || calls.isEmpty()) { answer = message.path("content").asString(""); break; }
                    var snapshot = Set.copyOf(visible);
                    for (var call : calls) {
                        var fn = call.path("function");
                        String name = fn.path("name").asString();
                        String value;
                        if (name.equals("toolSearchTool")) {
                            var names = SemanticSearchTest.search(index, task, fn.path("arguments").path("query").asString(""));
                            assertTrue(names.stream().allMatch(n -> allowed.stream().anyMatch(d -> d.toolName().equals(n))));
                            visible.addAll(names);
                            value = JSON.writeValueAsString(names);
                        } else if (snapshot.contains(name)) {
                            if (!expected.contains(name) || executed.contains(name)) wrong++;
                            executed.add(name);
                            value = "OK-" + Math.abs(name.hashCode());
                        } else { wrong++; value = "Denied"; }
                        history.add(Map.of("role", "tool", "tool_name", name, "content", value));
                    }
                }
                boolean complete = executed.equals(expected) && (restricted ? answer.strip().equals("NONE") : !answer.isBlank());
                for (String required : expected) complete &= answer.contains("OK-" + Math.abs(required.hashCode()));
                if (complete) success++;
                index.clearIndex(task);
            }
            System.out.printf("task-p0 %s success=%d/4 wrongCalls=%d chat=%d in=%d out=%d ms=%d%n", strategy,
                    success, wrong, requests, input, output, (System.nanoTime()-start)/1000000);
        }
    }

    @Test void localRankingAndSelection() throws Exception {
        var client = HttpClient.newHttpClient();
        for (String strategy : List.of("lucene", "vector", "hybrid")) {
            var config = SemanticSearch.from(Map.of("CODETUI_TOOL_SEARCH_STRATEGY", strategy,
                    "CODETUI_EMBEDDING_PROVIDER", "ollama", "CODETUI_EMBEDDING_MODEL", "Qwen3-Embedding:0.6b",
                    "CODETUI_EMBEDDING_TIMEOUT_SECONDS", "90", "CODETUI_EMBEDDING_FALLBACK", "strict"));
            var index = new McpDiscoveryAdvisor.Names(config);
            index.indexTools("local", DOCS);
            try {
                for (boolean dynamic : List.of(false, true)) {
                    int success = 0, wrong = 0, inputs = 0, outputs = 0, requests = 0, returned = 0;
                    long start = System.nanoTime();
                    for (Task task : TASKS) {
                        var hits = index.search(new ToolSearchRequest("local", task.query(), 5, null)).toolReferences();
                        // 仅实验：首位操作名包含查询中一个完整的长词时缩至两项，不看目标标签。
                        if (dynamic && hits.size() > 2) {
                            String top = hits.get(0).toolName();
                            var words = Arrays.asList(top.substring(top.lastIndexOf("__") + 2).split("_"));
                            if (Arrays.stream(task.query().split(" ")).anyMatch(w -> w.length() >= 5 && words.contains(w))) {
                                hits = hits.subList(0, 2);
                            }
                        }
                        returned += hits.size();
                        String choice = "NONE";
                        if (!hits.isEmpty()) {
                            var names = hits.stream().map(ToolReference::toolName).toList();
                            var tools = DOCS.stream().filter(d -> names.contains(d.toolName())).map(d -> Map.of("type", "function",
                                    "function", Map.of("name", d.toolName(), "description", d.summary(), "parameters", Map.of("type", "object", "properties", Map.of())))).toList();
                            var body = Map.of("model", "qwen3.5:9b", "stream", false, "think", false, "tools", tools,
                                    "options", Map.of("temperature", 0, "num_predict", 100, "num_ctx", 4096),
                                    "messages", List.of(Map.of("role", "system", "content", "Call exactly one matching tool. If none applies reply NONE."),
                                            Map.of("role", "user", "content", task.query())));
                            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:11434/api/chat"))
                                    .timeout(Duration.ofSeconds(120)).header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body))).build();
                            var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
                            assertEquals(200, response.statusCode());
                            var result = JSON.readTree(response.body());
                            assertTrue(result.path("done").asBoolean(false));
                            inputs += result.path("prompt_eval_count").asInt();
                            outputs += result.path("eval_count").asInt();
                            requests++;
                            var calls = result.path("message").path("tool_calls");
                            if (calls.isArray() && !calls.isEmpty()) {
                                choice = calls.get(0).path("function").path("name").asString();
                                wrong += calls.size() - 1;
                                if (!names.contains(choice)) choice = "INVALID";
                            }
                        }
                        if (task.expected().equals(choice)) success++;
                        else if (!choice.equals("NONE")) wrong++;
                    }
                    System.out.printf("local-p0 %s dynamic=%s correct=%d/5 wrongCalls=%d returned=%d chat=%d in=%d out=%d ms=%d status=%s%n",
                            strategy, dynamic, success, wrong, returned, requests, inputs, outputs, (System.nanoTime()-start)/1000000, config.status());
                }
            } finally { index.clearIndex("local"); }
        }
    }
}
