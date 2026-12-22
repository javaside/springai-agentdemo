package io.github.javaside.springai.codetui.agent.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HTTP 层补丁的纯函数部分：给缺 {@code id} 的 {@code functionResponse} 回填对应 {@code functionCall.id}。
 * Spring AI 的 Gemini 模块 2.1.1 回放 functionCall 时带 id、映射工具结果时丢 id（上游 400
 * 「missing functionResponse.id」，2026-12-22 真机）。
 */
class GeminiFunctionResponseIdInterceptorTest {

    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER = new com.fasterxml.jackson.databind.ObjectMapper();

    /** 按语义比较：回填的 id 是追加到对象尾部的，键序与手写期望串不同，字节比较没有意义。 */
    private static void assertJsonEquals(String expected, String actual) {
        try {
            assertEquals(MAPPER.readTree(expected), MAPPER.readTree(actual));
        } catch (Exception e) {
            throw new AssertionError("不是合法 JSON：" + e.getMessage(), e);
        }
    }

    private static String call(String id, String name) {
        return "{\"functionCall\":{\"id\":\"" + id + "\",\"name\":\"" + name + "\",\"args\":{}}}";
    }

    private static String response(String id, String name) {
        return "{\"functionResponse\":{" + (id == null ? "" : "\"id\":\"" + id + "\",") + "\"name\":\"" + name + "\",\"response\":{\"result\":\"ok\"}}}";
    }

    private static String body(String... parts) {
        StringBuilder sb = new StringBuilder("{\"contents\":[");
        for (int i = 0; i < parts.length; i++) {
            sb.append(i == 0 ? "" : ",").append("{\"role\":\"").append(i % 2 == 0 ? "user" : "model").append("\",\"parts\":[").append(parts[i]).append("]}");
        }
        return sb.append("],\"generationConfig\":{\"temperature\":0.7}}").toString();
    }

    @Test
    void backfillsMissingResponseIdFromMatchingCall() {
        String fixed = GeminiFunctionResponseIdInterceptor.backfill(body("{\"text\":\"hi\"}", call("call_abc", "get_weather"), response(null, "get_weather")));
        assertJsonEquals(body("{\"text\":\"hi\"}", call("call_abc", "get_weather"), response("call_abc", "get_weather")), fixed);
    }

    @Test
    void parallelCallsOfSameNameAreMatchedInOrder() {
        String in = body(call("a", "t"), call("b", "t"), response(null, "t"), response(null, "t"));
        String fixed = GeminiFunctionResponseIdInterceptor.backfill(in);
        assertJsonEquals(body(call("a", "t"), call("b", "t"), response("a", "t"), response("b", "t")), fixed);
    }

    @Test
    void responseThatAlreadyCarriesIdIsLeftAloneAndConsumesItsCall() {
        String in = body(call("a", "t"), call("b", "t"), response("b", "t"), response(null, "t"));
        String fixed = GeminiFunctionResponseIdInterceptor.backfill(in);
        assertJsonEquals(body(call("a", "t"), call("b", "t"), response("b", "t"), response("a", "t")), fixed);
    }

    @Test
    void callWithoutIdLeavesResponseUntouched() {
        String in = body("{\"functionCall\":{\"name\":\"t\",\"args\":{}}}", response(null, "t"));
        String fixed = GeminiFunctionResponseIdInterceptor.backfill(in);
        assertFalse(fixed.contains("\"id\""), "没有可回带的 id 时不得凭空造一个：" + fixed);
    }

    @Test
    void unrelatedOrMalformedBodiesPassThroughUnchanged() {
        for (String in : new String[]{"{\"contents\":[{\"parts\":[{\"text\":\"hi\"}]}]}", "{\"foo\":1}", "not json", "{}"}) {
            assertSame(in, GeminiFunctionResponseIdInterceptor.backfill(in), in);
        }
    }

    /** 补丁必须挂在 provider 造的每一个 client 上（含带代理的那份），否则真机第二轮必 400。 */
    @Test
    void providerHttpClientCarriesTheInterceptor() {
        for (okhttp3.OkHttpClient c : new okhttp3.OkHttpClient[]{
                GeminiProvider.httpClient(LlmTimeouts.from(e -> null), null),
                GeminiProvider.httpClient(LlmTimeouts.from(e -> null), GeminiProxy.parse("http://127.0.0.1:7890").orElseThrow())}) {
            assertTrue(c.interceptors().stream().anyMatch(GeminiFunctionResponseIdInterceptor.class::isInstance),
                    "OkHttpClient 必须带 GeminiFunctionResponseIdInterceptor，实际：" + c.interceptors());
        }
    }
}
