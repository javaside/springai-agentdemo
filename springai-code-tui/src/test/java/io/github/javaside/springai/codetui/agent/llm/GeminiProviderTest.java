package io.github.javaside.springai.codetui.agent.llm;

import okhttp3.OkHttpClient;
import org.junit.jupiter.api.Test;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;

import java.net.Proxy;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeminiProviderTest {

    @Test
    void nullOrBlankKey_isUnavailable() {
        assertFalse(new GeminiProvider(null).available());
        assertFalse(new GeminiProvider("  ").available());
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> new GeminiProvider(" ").chatModel());
        assertTrue(e.getMessage().contains("GEMINI_API_KEY"), "提示要指出缺哪个环境变量，实际：" + e.getMessage());
    }

    @Test
    void builtInList_orderIsFixedAndFirstIsDefault() {
        GeminiProvider p = new GeminiProvider("k");
        assertEquals("gemini", p.id());
        assertEquals(
                List.of("gemini-3.8-flash", "gemini-4-carbon", "gemini-4-neon", "gemini-helium", "gemini-3.5-flash-lite"),
                p.models().stream().map(ModelOption::id).toList());
        assertEquals("gemini-3.8-flash", p.defaultModel());
        assertTrue(p.available());
    }

    /** 模块构造器的默认 model 是已被 Google 弃用的 gemini-2.5-flash——每请求 options 必须显式带 model。 */
    @Test
    void optionsCarryExplicitModel() {
        assertEquals("gemini-4-carbon",
                ((GoogleGenAiChatOptions) new GeminiProvider("k").options("gemini-4-carbon")).getModel());
    }

    @Test
    void modelsEnvOverridesBuiltInList() {
        GeminiProvider p = new GeminiProvider("k", null, "a, b");
        assertEquals(List.of("a", "b"), p.models().stream().map(ModelOption::id).toList());
        assertEquals("a", p.defaultModel());
    }

    @Test
    void httpClient_mirrorsLlmTimeoutsAndDisablesCallTimeout() {
        OkHttpClient c = GeminiProvider.httpClient(LlmTimeouts.from(e -> null), null);
        assertEquals(30_000, c.connectTimeoutMillis());
        assertEquals(300_000, c.readTimeoutMillis(), "read 取 LlmTimeouts 默认 300s");
        assertEquals(300_000, c.writeTimeoutMillis());
        assertEquals(0L, c.callTimeoutMillis(), "callTimeout=0 即禁用总时长（同 OpenAiTimeouts.request=ZERO）");
        OkHttpClient tuned = GeminiProvider.httpClient(
                LlmTimeouts.from(e -> e.equals(LlmTimeouts.READ_TIMEOUT_ENV) ? "42" : null), null);
        assertEquals(42_000, tuned.readTimeoutMillis());
        assertEquals(42_000, tuned.writeTimeoutMillis());
        assertNull(c.proxy(), "没配代理就不设 Proxy，让 OkHttp 走系统默认");
    }

    @Test
    void httpClient_installsProxyAndAuthenticator() throws java.io.IOException {   // Authenticator.authenticate 声明 throws IOException
        // 带用户名密码的代理：认证器必须回一个带 Proxy-Authorization 的请求（断言真实产出，不断言「非 null」——
        // OkHttp 默认就有 Authenticator.NONE，非 null 断言杀不死任何实现）
        OkHttpClient auth = GeminiProvider.httpClient(LlmTimeouts.from(e -> null),
                GeminiProxy.parse("http://u:p@127.0.0.1:7890").orElseThrow());
        assertEquals(Proxy.Type.HTTP, auth.proxy().type());
        assertEquals(okhttp3.Credentials.basic("u", "p"),   // Credentials.basic 自带 "Basic " 前缀，返回的就是完整头值
                auth.proxyAuthenticator().authenticate(null, proxyChallenge()).header("Proxy-Authorization"));
        // 无凭据的代理：不装认证器（默认 NONE 对挑战回 null）
        OkHttpClient anonymous = GeminiProvider.httpClient(LlmTimeouts.from(e -> null),
                GeminiProxy.parse("http://127.0.0.1:7890").orElseThrow());
        assertNull(anonymous.proxyAuthenticator().authenticate(null, proxyChallenge()));
    }

    private static okhttp3.Response proxyChallenge() {
        return new okhttp3.Response.Builder()
                .request(new okhttp3.Request.Builder().url("http://example.com/").build())
                .protocol(okhttp3.Protocol.HTTP_1_1).code(407).message("Proxy Authentication Required")
                .build();
    }

    @Test
    void proxyParsing_variants() {
        GeminiProxy plain = GeminiProxy.parse("http://127.0.0.1:7890").orElseThrow();
        assertEquals(Proxy.Type.HTTP, plain.proxy().type());
        assertEquals("/127.0.0.1:7890", plain.proxy().address().toString());
        assertNull(plain.username());
        assertNull(plain.password());
        // https:// 的代理也按 HTTP 代理（CONNECT 隧道）处理——OkHttp 的 Proxy.Type 没有 HTTPS 这一档
        GeminiProxy auth = GeminiProxy.parse("https://u:p@example.com:8444").orElseThrow();
        assertEquals(Proxy.Type.HTTP, auth.proxy().type());
        assertEquals("u", auth.username());
        assertEquals("p", auth.password());
        assertTrue(GeminiProxy.parse(null).isEmpty());
        assertTrue(GeminiProxy.parse("  ").isEmpty());
        for (String bad : List.of("socks5://127.0.0.1:1080", "127.0.0.1:7890", "http://127.0.0.1")) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> GeminiProxy.parse(bad), bad);
            assertTrue(e.getMessage().contains("GEMINI_PROXY"), "错误要指出是哪个变量配错，实际：" + e.getMessage());
        }
        // 带凭据但配错的值：消息里只能看到 ***，不能看到密码
        IllegalArgumentException redacted = assertThrows(IllegalArgumentException.class,
                () -> GeminiProxy.parse("http://u:secret123@127.0.0.1"));
        assertFalse(redacted.getMessage().contains("secret123"), "错误消息不得回显代理密码：" + redacted.getMessage());
        assertTrue(redacted.getMessage().contains("u:***@") || redacted.getMessage().contains("***@"),
                "要保留 host:port 方便定位，实际：" + redacted.getMessage());
    }

    @Test
    void chatModel_buildsWithoutNetwork() {
        assertNotNull(new GeminiProvider("k").chatModel());
        assertNotNull(new GeminiProvider("k", "http://127.0.0.1:1", null).chatModel());
        assertNotNull(new GeminiProvider("k", null, null, "http://127.0.0.1:7890").chatModel());
    }

    /**
     * google-genai SDK 自带 RetryInterceptor（默认 5 次、指数退避到 60s，408/429/5xx 与 IOException 都重试），
     * 叠在 code-tui 的 RetryPolicy 之下会让一次挂死的读超时拖到 5×300s 才交还——必须关掉，重试只留我们这一层
     * （与 OpenAI 分支「SDK 内部重试不越权」同一口径，但这里 SDK 默认太激进，显式关）。
     */
    @Test
    void sdkRetriesAreDisabled_codeTuiRetryPolicyIsTheOnlyRetryLayer() {
        com.google.genai.types.HttpOptions options = GeminiProvider.httpOptions("");
        assertEquals(1, options.retryOptions().orElseThrow().attempts().orElseThrow(),
                "SDK 自身重试必须设为 1 次尝试（=不重试）");
        assertEquals("v1beta", options.apiVersion().orElseThrow(), "API 版本显式钉住，不吃 SDK 默认的 v1");
        assertTrue(options.baseUrl().isEmpty(), "没配 GEMINI_BASE_URL 就不覆盖，走 SDK 内置主机");
        assertEquals("http://127.0.0.1:1", GeminiProvider.httpOptions("http://127.0.0.1:1").baseUrl().orElseThrow());
    }

    /**
     * 代理配错不能在装配期把全家启动搞崩（createProviderRegistry 对七家都是急切构造）：
     * 构造期只存原文，真正用到 Gemini 时才解析报错；错误消息绝不能回显 user:pass。
     */
    @Test
    void malformedProxy_onlyFailsWhenGeminiIsUsed_andNeverEchoesCredentials() {
        GeminiProvider bad = new GeminiProvider("k", null, null, "http://u:secret123@127.0.0.1");
        assertTrue(bad.available(), "构造期不解析代理：配了 key 就 available");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, bad::chatModel);
        assertTrue(e.getMessage().contains("GEMINI_PROXY"), "要指出是哪个变量配错，实际：" + e.getMessage());
        assertFalse(e.getMessage().contains("secret123"), "错误消息不得回显代理密码：" + e.getMessage());
        assertFalse(bad.toString().contains("secret123"));
    }
}
