package io.github.javaside.springai.codetui.agent.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.Buffer;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * OkHttp 应用层拦截器：给缺 {@code id} 的 {@code functionResponse} 回填对应 {@code functionCall.id}。
 *
 * <p><b>为什么要在 HTTP 层补</b>：Google 的契约是「模型给 functionCall 带 id 时，客户端必须把同一个 id 放进
 * functionResponse」。Spring AI 的 Gemini 模块 2.1.1 回放 functionCall 时带 id（{@code toFunctionCall}），
 * 映射工具结果时却只写 name + response、丢掉 id（{@code GoogleGenAiChatModel.java:304-312}）。上游严格执行，
 * 报 {@code 400 invalid Gemini function call history: ... missing functionResponse.id}——工具调用后的第二轮必挂
 * （2026-12-22 真机踩到）。模块内没有可插拔的转换点，而 OkHttpClient 本来就是我们自己建的，所以在这里补——
 * 与 DeepSeek 思考/视觉「靠 HTTP 层改写请求体」同一手法。
 *
 * <p>匹配规则：按 name 建队列，functionCall 依出现顺序入队，functionResponse 缺 id 时取队首；已带 id 的
 * response 把同 id 从队列里移除（保持并行调用一一配对）。无 id 可回带时原样放行——绝不凭空造 id。
 */
final class GeminiFunctionResponseIdInterceptor implements Interceptor {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Override
    public Response intercept(Chain chain) throws IOException {
        Request request = chain.request();
        RequestBody body = request.body();
        MediaType type = body == null ? null : body.contentType();
        if (!"POST".equals(request.method()) || type == null || !type.toString().contains("json")) {
            return chain.proceed(request);
        }
        Buffer buffer = new Buffer();
        body.writeTo(buffer);
        String json = buffer.readUtf8();
        String fixed = backfill(json);
        if (fixed == json) {
            return chain.proceed(request);
        }
        // 改过体就要重建请求：Content-Length 由 BridgeInterceptor 按新体重算，先摘掉可能已设的旧值
        return chain.proceed(request.newBuilder()
                .removeHeader("Content-Length")
                .method(request.method(), RequestBody.create(fixed, type))
                .build());
    }

    /** 纯函数：返回改写后的 JSON；无需改写时返回<b>同一引用</b>（调用方据此判断是否重建请求）。 */
    static String backfill(String json) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (IOException e) {
            return json;
        }
        if (root == null || !root.isObject()) {
            return json;
        }
        JsonNode contents = root.get("contents");
        if (contents == null || !contents.isArray()) {
            return json;
        }
        Map<String, Deque<String>> pendingIds = new HashMap<>();
        boolean changed = false;
        for (JsonNode content : contents) {
            JsonNode parts = content.get("parts");
            if (parts == null || !parts.isArray()) {
                continue;
            }
            for (JsonNode part : parts) {
                JsonNode call = part.get("functionCall");
                if (call != null && call.isObject()) {
                    String id = text(call.get("id"));
                    if (!id.isEmpty()) {
                        pendingIds.computeIfAbsent(text(call.get("name")), k -> new ArrayDeque<>()).add(id);
                    }
                    continue;
                }
                if (part.get("functionResponse") instanceof ObjectNode response) {
                    Deque<String> queue = pendingIds.get(text(response.get("name")));
                    String id = text(response.get("id"));
                    if (id.isEmpty()) {
                        if (queue != null && !queue.isEmpty()) {
                            response.put("id", queue.poll());
                            changed = true;
                        }
                    } else if (queue != null) {
                        queue.remove(id);
                    }
                }
            }
        }
        if (!changed) {
            return json;
        }
        try {
            return MAPPER.writeValueAsString(root);
        } catch (IOException e) {
            return json;
        }
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() ? "" : node.asText();
    }
}
