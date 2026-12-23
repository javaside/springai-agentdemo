package io.github.javaside.springai.codetui.agent.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.javaside.springai.codetui.agent.session.TokenUsageAccumulator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springaicommunity.agent.tools.AutoMemoryTools;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.messages.part.MessagePart;
import org.springframework.ai.chat.messages.part.ToolCallPart;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.google.genai.GoogleGenAiChatModel;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.support.ToolCallbacks;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Gemini provider 的<b>线级</b>验证：本地 {@code com.sun.net.httpserver} 伪装 Gemini 端点，不碰外网、不需要 key。
 * 钉的是「真实 SDK + 真实 Spring AI 模块 + 我们的 provider」拼起来之后在线上跑的形状：
 * URL / 鉴权头 / thought signature 是否落到 part 的 payload / usage 是否进累加器 /
 * code-tui 真实工具的 JSON Schema 能否过模块的 FunctionDeclaration 转换 / 取消是否立即返回。
 *
 * <p>夹具若与 SDK 真实形状不符，以记录到的真实请求为准修夹具——<b>不许为了变绿放宽断言</b>。
 */
class GeminiProviderWireTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String KEY = "test-key";
    private static final String TEXT_JSON = """
            {"candidates":[{"content":{"role":"model","parts":[{"text":"pong"}]},"finishReason":"STOP","index":0}],
             "usageMetadata":{"promptTokenCount":3,"candidatesTokenCount":1,"totalTokenCount":4},
             "modelVersion":"gemini-3.8-flash"}""";

    private HttpServer server;
    private ExecutorService serverExecutor;
    private String baseUrl;
    private final AtomicReference<Function<Recorded, Reply>> responder = new AtomicReference<>(r -> Reply.json(200, TEXT_JSON));
    private final ConcurrentLinkedQueue<Recorded> recorded = new ConcurrentLinkedQueue<>();

    record Recorded(String method, String path, Map<String, List<String>> headers, String body) {
        String header(String name) {
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey().equalsIgnoreCase(name)) return e.getValue().get(0);
            }
            return null;
        }
    }

    record Reply(int status, String contentType, byte[] body) {
        static Reply json(int status, String body) {
            return new Reply(status, "application/json", body.getBytes(StandardCharsets.UTF_8));
        }
        static Reply sse(String... frames) {
            StringBuilder sb = new StringBuilder();
            for (String f : frames) sb.append("data: ").append(f).append("\n\n");
            return new Reply(200, "text/event-stream", sb.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverExecutor = Executors.newCachedThreadPool();   // 「挂住」的夹具不能堵死单线程执行器
        server.setExecutor(serverExecutor);
        server.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                Recorded r = new Recorded(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                        exchange.getRequestHeaders(), new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                recorded.add(r);
                Reply reply = responder.get().apply(r);
                exchange.getResponseHeaders().add("Content-Type", reply.contentType());
                exchange.sendResponseHeaders(reply.status(), reply.body().length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(reply.body());
                    os.flush();
                }
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
        serverExecutor.shutdownNow();
    }

    private static GeminiProvider provider(String baseUrl) {
        return new GeminiProvider(KEY, baseUrl, null);
    }

    @Test
    void baseUrlOverrideAndApiKeyHeader() {
        GeminiProvider p = provider(baseUrl);
        ChatResponse response = p.chatModel().call(new Prompt("ping", p.options("gemini-3.8-flash")));
        assertEquals("pong", response.getResult().getOutput().getText());
        Recorded r = recorded.element();
        assertEquals("POST", r.method());
        assertTrue(r.path().startsWith("/v1beta/models/gemini-3.8-flash:generateContent"), "实际路径：" + r.path());
        assertEquals(KEY, r.header("x-goog-api-key"), "API key 必须走 Gemini 原生鉴权头");
        assertTrue(r.body().contains("\"ping\""), "用户消息要在请求体里，实际：" + r.body());
        assertEquals(3, response.getMetadata().getUsage().getPromptTokens().intValue(), "usageMetadata → Usage");
        assertEquals(1, response.getMetadata().getUsage().getCompletionTokens().intValue());
    }

    @Test
    void trailingSlashBaseUrlIsNormalisedBySdk() {
        GeminiProvider p = provider(baseUrl + "/");
        p.chatModel().call(new Prompt("ping", p.options("gemini-3.8-flash")));
        String path = recorded.element().path();
        assertTrue(path.startsWith("/v1beta/models/"), "实际路径：" + path);
        assertFalse(path.contains("//"), "尾斜杠不得产生双斜杠：" + path);
    }

    /**
     * 真机踩到的形状：中转站按 OpenAI 习惯被写成 {@code .../v1}，而版本由程序统一钉 v1beta——不去掉末尾版本段
     * 就会拼出 {@code /v1/v1beta/models/...} 被 404（2026-12-22 实测）。
     */
    @Test
    void versionedBaseUrlIsNormalisedToHostRoot() {
        for (String suffix : List.of("/v1", "/v1beta/", "/v1alpha")) {
            recorded.clear();
            GeminiProvider p = provider(baseUrl + suffix);
            p.chatModel().call(new Prompt("ping", p.options("gemini-3.8-flash")));
            String path = recorded.element().path();
            assertTrue(path.startsWith("/v1beta/models/gemini-3.8-flash:generateContent"),
                    "GEMINI_BASE_URL 末尾的 " + suffix + " 应被去掉，实际路径：" + path);
            assertFalse(path.contains("/v1/v1beta"), "不得拼出双重版本段：" + path);
        }
    }

    @Test
    void streamingFunctionCallKeepsThoughtSignatureAndUsage() {
        // SSE 的每帧必须单行 JSON：SDK 的 ResponseStream 按「data:」行切帧，跨行 JSON 会被截断解析失败
        responder.set(r -> Reply.sse(
                "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"functionCall\":{\"name\":\"get_weather\",\"args\":{\"city\":\"北京\"}},\"thoughtSignature\":\"c2ln\"}]},\"index\":0}],\"usageMetadata\":{\"promptTokenCount\":3,\"candidatesTokenCount\":1,\"totalTokenCount\":4}}",
                "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"\"}]},\"finishReason\":\"STOP\",\"index\":0}],\"usageMetadata\":{\"promptTokenCount\":3,\"candidatesTokenCount\":1,\"totalTokenCount\":4}}"));
        GeminiProvider p = provider(baseUrl);
        TokenUsageAccumulator accumulator = new TokenUsageAccumulator();
        List<ChatResponse> chunks = new UsageRecordingChatModel(p.chatModel(), accumulator)
                .stream(new Prompt("北京天气", p.options("gemini-3.8-flash")))
                .collectList().block(Duration.ofSeconds(10));
        assertNotNull(chunks);
        assertTrue(recorded.element().path().startsWith("/v1beta/models/gemini-3.8-flash:streamGenerateContent"),
                "流式路径，实际：" + recorded.element().path());

        ToolCallPart call = chunks.stream()
                .flatMap(c -> c.getResults().stream())
                .map(g -> (AssistantMessage) g.getOutput())
                .flatMap(m -> m.getParts().stream())
                .filter(MessagePart.class::isInstance)
                .map(part -> part instanceof ToolCallPart t ? t : null)
                .filter(t -> t != null)
                .findFirst().orElseThrow(() -> new AssertionError("流式响应里应产出 ToolCallPart，实际 parts："
                        + chunks.stream().flatMap(c -> c.getResults().stream()).map(g -> g.getOutput().getParts()).toList()));
        assertEquals("get_weather", call.toolCall().name());
        assertNotNull(call.payload(), "functionCall 上的 thoughtSignature 必须落到 part 的 payload（下一轮回放给 Gemini）");
        assertEquals(GoogleGenAiChatModel.PAYLOAD_THOUGHT_SIGNATURE, call.payload().kind());
        assertEquals("c2ln", call.payload().data(), "签名按 base64 原样保存");
        assertEquals(3L, accumulator.snapshot().promptTokens(), "流式 usage 要进会话级累加器");
        assertEquals(1L, accumulator.snapshot().completionTokens());
    }

    /**
     * 真机踩到的第二个形状（2026-12-22）：模型在 functionCall 上带了 {@code id}，Google 契约要求
     * functionResponse 原样回带；Spring AI 模块 2.1.1 回放 functionCall 时带 id、映射工具结果时却丢掉
     * （GoogleGenAiChatModel.java:304-312）——上游按「missing functionResponse.id」400。
     * 这里钉住我们的 HTTP 层补丁：functionResponse.id 必须等于对应 functionCall.id。
     */
    @Test
    void functionResponseEchoesFunctionCallId() throws IOException {
        responder.set(r -> {
            String path = r.path();
            if (path.contains(":streamGenerateContent")) {
                return Reply.sse(
                        "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"functionCall\":{\"id\":\"call_abc\",\"name\":\"get_weather\",\"args\":{\"city\":\"北京\"}},\"thoughtSignature\":\"c2ln\"}]},\"index\":0}],\"usageMetadata\":{\"promptTokenCount\":3,\"candidatesTokenCount\":1,\"totalTokenCount\":4}}",
                        "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"\"}]},\"finishReason\":\"STOP\",\"index\":0}],\"usageMetadata\":{\"promptTokenCount\":3,\"candidatesTokenCount\":1,\"totalTokenCount\":4}}");
            }
            return Reply.json(200, TEXT_JSON);
        });
        GeminiProvider p = provider(baseUrl);
        List<ChatResponse> chunks = p.chatModel().stream(new Prompt("北京天气", p.options("gemini-3.8-flash")))
                .collectList().block(Duration.ofSeconds(10));
        AssistantMessage callMessage = chunks.stream()
                .flatMap(c -> c.getResults().stream())
                .map(g -> (AssistantMessage) g.getOutput())
                .filter(AssistantMessage::hasToolCalls)
                .findFirst().orElseThrow();
        assertEquals("call_abc", callMessage.getToolCalls().get(0).id(), "模块应把 functionCall.id 放进 ToolCall.id");

        recorded.clear();
        List<org.springframework.ai.chat.messages.Message> history = List.of(
                new UserMessage("北京天气"),
                callMessage,
                org.springframework.ai.chat.messages.ToolResponseMessage.builder().responses(List.of(
                        new org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse(
                                callMessage.getToolCalls().get(0).id(), "get_weather", "晴"))).build());
        p.chatModel().call(new Prompt(history, p.options("gemini-3.8-flash")));

        JsonNode contents = JSON.readTree(recorded.element().body()).path("contents");
        JsonNode callPart = contents.path(1).path("parts").path(0).path("functionCall");
        JsonNode responsePart = contents.path(2).path("parts").path(0).path("functionResponse");
        assertEquals("call_abc", callPart.path("id").asText(), "模块回放 functionCall 时带 id");
        assertEquals("call_abc", responsePart.path("id").asText(),
                "functionResponse 必须回带 functionCall.id（模块丢了，HTTP 层补），实际 contents：" + contents);
    }

    record Point(int x, int y) { }

    /**
     * 真机形状（2026-12-23）：中转站对额度耗尽的模型回 429 + Gemini 错误体；Spring AI 模块把 SDK 异常包成
     * {@code RuntimeException("Failed to generate content", e)}。钉住两件事：① {@code shouldRetry} 沿 cause 链
     * 认它是瞬态；② 取文案能穿透包装话拿到 429 原文——模块哪天改了包装话，②先红。
     */
    @Test
    void quota429_isTransient_andItsTextIsNotMaskedByModuleWrapper() {
        responder.set(r -> new Reply(429, "application/json", (
                "{\"error\":{\"code\":429,\"message\":\"All credentials for model gemini-4-neon are cooling down\","
                        + "\"status\":\"RESOURCE_EXHAUSTED\"}}").getBytes(StandardCharsets.UTF_8)));
        GeminiProvider p = provider(baseUrl);
        RuntimeException err = assertThrows(RuntimeException.class, () -> p.chatModel()
                .stream(new Prompt("hi", p.options("gemini-4-neon")))
                .collectList().block(Duration.ofSeconds(10)));
        assertTrue(RetryPolicy.shouldRetry(err), "429 必须瞬态");
        String text = RetryPolicy.firstNonBlankMessage(err, "fallback");
        assertTrue(text.contains("429"), "取到的文案：" + text);
        assertTrue(text.contains("cooling down"), "取到的文案：" + text);

        // 走真实的出错行路径（ConversationState.onError → 「⚠ 出错：」），只断言性质、不猜 SDK 的拼接格式
        var state = new io.github.javaside.springai.codetui.ui.ConversationState();
        state.onTurnStarted(1L);
        state.onError(1L, err);
        String uiText = state.drainPending().stream()
                .filter(l -> l.kind() == io.github.javaside.springai.codetui.ui.ConversationState.OutputLine.Kind.ERROR)
                .findFirst().orElseThrow().text();
        assertTrue(uiText.startsWith("⚠ 出错：") && uiText.contains("429") && uiText.contains("cooling down"),
                "出错行应显示 429 原话，实际：" + uiText);
        assertFalse(uiText.contains("Failed to generate content"), "包装话不得盖住根因：" + uiText);
        assertFalse(uiText.contains("\n"), "出错行必须是单行：" + uiText);
    }
    enum Kind { A, B }

    @SuppressWarnings("unused")
    static class NestedTool {
        @Tool(description = "压 JsonSchemaConverter：嵌套 record 列表 + Map + enum + 基本类型")
        String nested(List<Point> points, Map<String, String> tags, Kind kind, int depth) {
            return "ok";
        }
    }

    @Test
    void realToolSchemasConvertToFunctionDeclarations(@TempDir Path tmp) throws IOException {
        var callbacks = new ArrayList<>(List.of(ToolCallbacks.from(AutoMemoryTools.builder().memoriesDir(tmp).build())));
        callbacks.addAll(List.of(ToolCallbacks.from(new NestedTool())));
        List<String> expectedNames = callbacks.stream().map(c -> c.getToolDefinition().name()).toList();

        GeminiProvider p = provider(baseUrl);
        GoogleGenAiChatOptions options = GoogleGenAiChatOptions.builder()
                .model("gemini-3.8-flash").toolCallbacks(callbacks).build();
        ChatResponse response = p.chatModel().call(new Prompt(List.of(new UserMessage("hi")), options));
        assertEquals("pong", response.getResult().getOutput().getText());

        JsonNode root = JSON.readTree(recorded.element().body());
        JsonNode decls = root.path("tools").path(0).path("functionDeclarations");
        assertTrue(decls.isArray() && decls.size() == expectedNames.size(),
                "每个 @Tool 一个 FunctionDeclaration，期望 " + expectedNames + "，实际 tools：" + root.path("tools"));
        List<String> actualNames = new ArrayList<>();
        for (JsonNode d : decls) {
            actualNames.add(d.path("name").asText());
            assertEquals("OBJECT", d.path("parameters").path("type").asText(), d.path("name").asText() + " 的参数 schema 根必须是 OBJECT");
            assertTrue(d.path("parameters").path("properties").isObject(), d.path("name").asText() + " 缺 properties");
        }
        assertEquals(expectedNames.stream().sorted().toList(), actualNames.stream().sorted().toList());
    }

    /**
     * 模块的流是「订阅线程上阻塞迭代」：code-tui 的主流水线在 boundedElastic 上订阅（CodingAgent），
     * 这里照同样的方式订阅，验证 Esc 取活的两个可见承诺——subscribe 立即返回、dispose 立即返回。
     * 代价（后台线程会把这一条响应读完才回池）见 GeminiProvider 类注释，不在离线测试里断言。
     */
    @Test
    void cancelReturnsPromptlyWhileServerStalls() throws Exception {
        responder.set(r -> {
            try { Thread.sleep(5_000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            return Reply.json(200, TEXT_JSON);
        });
        GeminiProvider p = provider(baseUrl);
        AtomicReference<Throwable> error = new AtomicReference<>();
        long t0 = System.nanoTime();
        var disposable = reactor.core.publisher.Flux.defer(() -> p.chatModel().stream(new Prompt("ping", p.options("gemini-3.8-flash"))))
                .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic())
                .subscribe(c -> { }, error::set);
        long subscribeMs = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(subscribeMs < 1_000, "subscribe 必须立即返回（实际 " + subscribeMs + "ms）");

        long deadline = System.currentTimeMillis() + 2_000;
        while (recorded.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20);
        assertEquals(1, recorded.size(), "请求应已打到本地端点，此时一个 boundedElastic 线程正阻塞等响应");

        long t1 = System.nanoTime();
        disposable.dispose();
        long disposeMs = (System.nanoTime() - t1) / 1_000_000;
        assertTrue(disposeMs < 1_000, "dispose 必须立即返回（实际 " + disposeMs + "ms）：阻塞迭代不能把取消方也卡住");
    }
}
