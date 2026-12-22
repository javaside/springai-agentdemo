# Gemini 内置 provider + Spring AI 2.1.1 升级 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** code-tui 的 `/model` 多一家 `gemini`（默认 `gemini-3.8-flash`），思考/视觉/窗口/重试四条链路同等待遇；前置把 `spring-ai.version` 升到 2.1.1。

**Architecture:** `GeminiProvider implements LlmProvider` 包装 Spring AI 原生模块 `GoogleGenAiChatModel`（依赖 `spring-ai-google-genai` 2.1.1，底层 google-genai SDK 2.7.0）；
client 用自建 OkHttpClient 承载超时与代理；错误经既有 `RetryPolicy` 新增 `ApiException` 判据接管重试。

**Tech Stack:** Java 17、Spring AI 2.1.1（BOM）、google-genai 2.7.0、OkHttp 4.12、JUnit 5、Reactor。

**Spec:** [docs/superpowers/specs/2026-12-22-gemini-provider-design.md](../specs/2026-12-22-gemini-provider-design.md)

## Global Constraints

- 语言级别锁 17；注释/错误消息中文；注释写「为什么」。
- 分支 `feature/gemini-provider`（自 `main`），**只两个提交**：提交 1 `build:` 升级 2.1.1，提交 2 `feat:` Gemini 接入（含 spec/plan 文档）；完成后 `--no-ff` 合并 `main`。
- 工作区里 `springai-agent-demo/README.md` 与 `SessionCompactionDemo.java` 是用户的未提交改动：**只按文件名 `git add`，禁止 `git add -A` / `git add .`**。
- 不动项目版本号、`CHANGELOG.md`、`docs/release-notes/`。
- 测试命令一律带作用域：`mvn -pl springai-code-tui -am test -Dtest='Xxx' -Dsurefire.failIfNoSpecifiedTests=false`；全量 `mvn -pl springai-code-tui -am clean test`；禁止整仓 `mvn test`。
- 真机测试双门控：`@EnabledIfEnvironmentVariable(named = "CODETUI_LIVE_TESTS", matches = "1")` + `GEMINI_API_KEY`；测试与文档**绝不出现明文 key**。
- 内置模型恰好五个、顺序固定：`gemini-3.8-flash`（默认）、`gemini-4-carbon`、`gemini-4-neon`、`gemini-helium`、`gemini-3.5-flash-lite`。
- 思考档位：`gemini-helium`、`gemini-3.5-flash-lite` → `minimal, low, medium, high`；其余与未知模型 → `low, medium, high`；一律 `supportsDisable=false`。
- 窗口表五个模型均为 `1_048_576`；视觉名单用五个**精确 id**（不加宽前缀 `gemini-`）。
- provider 稳定 id = `gemini`；环境变量 `GEMINI_API_KEY` / `GEMINI_BASE_URL` / `GEMINI_MODELS` / `GEMINI_PROXY`。

## Review Focus

1. **Esc 取消**：Gemini 模块的流是阻塞迭代，取消后后台线程读完该条响应才回池——期望界面立即恢复、不卡 TUI。离线无法断言线程回池；由 Task 6 的 `cancelReturnsPromptlyWhileServerStalls` 钉住「dispose 立即返回且不抛」，并在类注释写明代价。
2. **`GEMINI_BASE_URL` 尾部斜杠**：SDK 自行去掉尾斜杠；Task 6 用带 `/` 的 baseUrl 再打一次，期望路径仍是 `/v1beta/models/...`（不出现 `//`）。
3. **空白 key**：`"  "` 视为未配置（`available()==false`，`chatModel()` 抛 `IllegalStateException` 且消息含 `GEMINI_API_KEY`）。Task 2。
4. **4xx 包装错误**：模块把 `ApiException(400/401/403)` 包进 `RuntimeException("Failed to generate content", e)`——期望 `shouldRetry` 沿 cause 链否决。Task 5。
5. **代理 URL 变体**：`https://host:port` 按 HTTP 代理（CONNECT）处理；`socks5://`、无端口、非 http(s) scheme 一律抛 `IllegalArgumentException`（消息含原值）。Task 2。

---

### Task 1: Spring AI 2.1.0 → 2.1.1（提交 1）

**Files:**
- Create: `springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/llm/SdkClientVersionPinTest.java`
- Modify: `pom.xml:74`（`spring-ai.version`）、`pom.xml:71-73`（注释不动）
- Modify: `springai-code-tui/pom.xml:30-45`（`anthropic-java-client-okhttp` 3.8.0 → 3.18.0；注释「2.1.0 对应 openai 4.101.0 / anthropic 3.8.0」→「2.1.1 对应 openai 4.101.0 / anthropic 3.18.0」）
- Modify: `README.md:202`（`Spring AI 2.1.0` → `Spring AI 2.1.1`）

**Interfaces:**
- Produces: 类路径上 `anthropic-java-core` 与 `anthropic-java-client-okhttp`、`openai-java-core` 与 `openai-java-client-okhttp` 版本严格一致（由测试钉住）。

- [ ] **Step 1: 开分支**

Run: `git switch -c feature/gemini-provider`　Expected: 当前分支为 `feature/gemini-provider`，`git status --short` 仍只列出用户那两个改动。

- [ ] **Step 2: 写钉版本一致性的测试 `SdkClientVersionPinTest`**

```java
package io.github.javaside.springai.codetui.agent.llm;

class SdkClientVersionPinTest {
    @Test void anthropicOkhttpClientMatchesCore() {
        assertEquals(implVersion(com.anthropic.core.Timeout.class),
                implVersion(com.anthropic.client.okhttp.AnthropicOkHttpClient.class),
                "anthropic-java-client-okhttp 必须与 spring-ai 传入的 anthropic-java-core 同版（错配=运行期 NoSuchMethodError）");
    }
    @Test void openAiOkhttpClientMatchesCore() {
        assertEquals(implVersion(com.openai.core.http.HttpClient.class),
                implVersion(com.openai.client.okhttp.OpenAIOkHttpClient.class));
    }
    private static String implVersion(Class<?> c) {
        String v = c.getPackage().getImplementationVersion();
        assertNotNull(v, c + " 所在 jar 的 manifest 缺 Implementation-Version");
        return v;
    }
}
```

- [ ] **Step 3: 在 2.1.0 基线上跑，确认测试本身有效**

Run: `mvn -pl springai-code-tui -am test -Dtest='SdkClientVersionPinTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: PASS（基线 3.8.0=3.8.0、4.101.0=4.101.0）。

- [ ] **Step 4: 只把 `spring-ai.version` 改成 2.1.1，看红**

Run: 同 Step 3。Expected: **FAIL**，消息含 `expected:<3.18.0> but was:<3.8.0>`——这就是「忘了同步 client」在运行期炸裂前的红灯。

- [ ] **Step 5: 同步 `anthropic-java-client-okhttp` 3.18.0 + 改 pom 注释 + README:202**

- [ ] **Step 6: 复跑钉测试**

Run: 同 Step 3。Expected: PASS。

- [ ] **Step 7: 全量回归（必须 clean）**

Run: `mvn -pl springai-code-tui -am clean test`　Expected: `BUILD SUCCESS`，Tests run 无 Failures/Errors（确认输出里没有 `CODETUI_LIVE_TESTS` 门控的真机用例被执行）。

- [ ] **Step 8: 对齐 CI 的打包**

Run: `mvn -DskipTests package`　Expected: `BUILD SUCCESS`。

- [ ] **Step 9: 提交 1**

```bash
git add pom.xml springai-code-tui/pom.xml README.md springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/llm/SdkClientVersionPinTest.java
git commit -m "build: 升级 spring-ai 2.1.1——anthropic SDK client 同步 3.18.0 并钉住版本一致性"
```

---

### Task 2: `GeminiProvider` 骨架（清单 / client 超时 / 代理 / baseUrl）

**Files:**
- Modify: `springai-code-tui/pom.xml`（`spring-ai-openai` 依赖之后加 `spring-ai-google-genai`，版本走 BOM，注释写明模块默认 model 是已弃用的 `gemini-2.5-flash`、每请求必须显式传 model）
- Create: `springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/llm/GeminiProvider.java`
- Create: `springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/llm/GeminiProxy.java`（包私有）
- Test: `springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/llm/GeminiProviderTest.java`

**Interfaces:**
- Produces:
  - `public final class GeminiProvider implements LlmProvider`
  - `public GeminiProvider(String apiKey)`、`public GeminiProvider(String apiKey, String baseUrl, String modelsEnv)`、
    `public GeminiProvider(String apiKey, String baseUrl, String modelsEnv, String proxy)`
  - `static OkHttpClient httpClient(LlmTimeouts timeouts, GeminiProxy proxy)`（包私有；connect 30s、read/write = `timeouts.readTimeout()`、callTimeout=0）
  - `record GeminiProxy(Proxy proxy, String username, String password)` + `static Optional<GeminiProxy> parse(String raw)`（包私有）

- [ ] **Step 1: 写失败测试 `GeminiProviderTest`**（断言值照抄）

```java
@Test void nullOrBlankKey_isUnavailable() {
    assertFalse(new GeminiProvider(null).available());
    assertFalse(new GeminiProvider("  ").available());
    IllegalStateException e = assertThrows(IllegalStateException.class, () -> new GeminiProvider(" ").chatModel());
    assertTrue(e.getMessage().contains("GEMINI_API_KEY"));
}
@Test void builtInList_orderIsFixedAndFirstIsDefault() {
    GeminiProvider p = new GeminiProvider("k");
    assertEquals("gemini", p.id());
    assertEquals(List.of("gemini-3.8-flash", "gemini-4-carbon", "gemini-4-neon", "gemini-helium", "gemini-3.5-flash-lite"),
            p.models().stream().map(ModelOption::id).toList());
    assertEquals("gemini-3.8-flash", p.defaultModel());
}
@Test void optionsCarryExplicitModel() {
    assertEquals("gemini-4-carbon",
            ((GoogleGenAiChatOptions) new GeminiProvider("k").options("gemini-4-carbon")).getModel());
}
@Test void modelsEnvOverridesBuiltInList() {
    assertEquals("my-gemini", new GeminiProvider("k", null, "my-gemini").defaultModel());
}
@Test void httpClient_mirrorsLlmTimeoutsAndDisablesCallTimeout() {
    OkHttpClient c = GeminiProvider.httpClient(LlmTimeouts.from(e -> null), null);
    assertEquals(30_000, c.connectTimeoutMillis());
    assertEquals(300_000, c.readTimeoutMillis());
    assertEquals(300_000, c.writeTimeoutMillis());
    assertEquals(0L, c.callTimeoutMillis());
    assertEquals(42_000, GeminiProvider.httpClient(LlmTimeouts.from(e -> e.equals("CODETUI_LLM_READ_TIMEOUT_SECONDS") ? "42" : null), null).readTimeoutMillis());
}
@Test void proxyParsing_variants() {
    GeminiProxy plain = GeminiProxy.parse("http://127.0.0.1:7890").orElseThrow();
    assertEquals(Proxy.Type.HTTP, plain.proxy().type());
    assertEquals("/127.0.0.1:7890", plain.proxy().address().toString());
    assertNull(plain.username());
    GeminiProxy auth = GeminiProxy.parse("https://u:p@example.com:8444").orElseThrow();
    assertEquals(Proxy.Type.HTTP, auth.proxy().type());
    assertEquals("u", auth.username());
    assertEquals("p", auth.password());
    assertTrue(GeminiProxy.parse(null).isEmpty());
    assertTrue(GeminiProxy.parse("  ").isEmpty());
    assertThrows(IllegalArgumentException.class, () -> GeminiProxy.parse("socks5://127.0.0.1:1080"));
    assertThrows(IllegalArgumentException.class, () -> GeminiProxy.parse("127.0.0.1:7890"));
    assertThrows(IllegalArgumentException.class, () -> GeminiProxy.parse("http://127.0.0.1"));
}
@Test void chatModel_buildsWithoutNetwork() {
    assertNotNull(new GeminiProvider("k").chatModel());
    assertNotNull(new GeminiProvider("k", "http://127.0.0.1:1", null).chatModel());
}
```

- [ ] **Step 2: 跑红**　Run: `mvn -pl springai-code-tui -am test -Dtest='GeminiProviderTest' -Dsurefire.failIfNoSpecifiedTests=false`　Expected: 编译失败（类不存在）。

- [ ] **Step 3: 加依赖 + 实现 `GeminiProxy`、`GeminiProvider`**
  - `GeminiProxy.parse`：`new URI(raw)`；scheme 只认 `http`/`https`（都映射 `Proxy.Type.HTTP`）；host 与 port 都必须有；`getUserInfo()` 含 `:` 时拆用户名/密码（URL-decode）。
  - `GeminiProvider.httpClient`：`new OkHttpClient.Builder().connectTimeout(timeouts.connectTimeout()).readTimeout(read).writeTimeout(read)`，不调 `callTimeout`；proxy 非空时 `.proxy(proxy.proxy())`，有用户名时再 `.proxyAuthenticator((route, response) -> response.request().newBuilder().header("Proxy-Authorization", Credentials.basic(user, pass)).build())`。
  - `chatModel()`：`Client.builder().apiKey(apiKey).clientOptions(ClientOptions.builder().customHttpClient(okHttp).build())`；baseUrl 非空时 `.httpOptions(HttpOptions.builder().baseUrl(baseUrl).build())`；
    `GoogleGenAiChatModel.builder().genAiClient(client).options((GoogleGenAiChatOptions) options(defaultModel())).build()`。类注释写清：模块默认 model 已弃用、流式阻塞的代价（引 spec §4.3）。
  - `options(modelId)`：`GoogleGenAiChatOptions.builder().model(modelId).build()`。

- [ ] **Step 4: 跑绿**　Run: 同 Step 2　Expected: PASS。

---

### Task 3: 思考档位

**Files:**
- Modify: `springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/llm/GeminiProvider.java`
- Test: `springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/llm/ProviderThinkingOptionsTest.java`（追加用例，沿用该文件风格）

**Interfaces:**
- Consumes: Task 2 的 `GeminiProvider` 构造器与 `options(String)`。
- Produces: `ThinkingCapabilities thinkingCapabilities(String modelId)`；`ChatOptions options(String modelId, ThinkingConfig config)`。

- [ ] **Step 1: 写失败测试**（追加到 `ProviderThinkingOptionsTest`）

```java
@Test void gemini_thinkingCapabilities_perModelEffortAndNeverDisable() {
    GeminiProvider p = new GeminiProvider("k");
    assertIterableEquals(List.of("low", "medium", "high"), p.thinkingCapabilities("gemini-3.8-flash").effortValues());
    assertIterableEquals(List.of("low", "medium", "high"), p.thinkingCapabilities("gemini-4-carbon").effortValues());
    assertIterableEquals(List.of("low", "medium", "high"), p.thinkingCapabilities("gemini-4-neon").effortValues());
    assertIterableEquals(List.of("minimal", "low", "medium", "high"), p.thinkingCapabilities("gemini-helium").effortValues());
    assertIterableEquals(List.of("minimal", "low", "medium", "high"), p.thinkingCapabilities("gemini-3.5-flash-lite").effortValues());
    assertIterableEquals(List.of("low", "medium", "high"), new GeminiProvider("k", null, "my-gemini").thinkingCapabilities("my-gemini").effortValues());
    for (String id : List.of("gemini-3.8-flash", "gemini-helium")) {
        assertTrue(p.thinkingCapabilities(id).configurable());
        assertFalse(p.thinkingCapabilities(id).supportsDisable(), "Gemini 3/4 思考恒开，minimal 只是近关");
    }
}
@Test void gemini_optionsThinking_defaultLeavesLevelNullAndEffortMapsToLevel() {
    GeminiProvider p = new GeminiProvider("k");
    assertNull(((GoogleGenAiChatOptions) p.options("gemini-3.8-flash", ThinkingConfig.defaults())).getThinkingLevel());
    assertEquals(GoogleGenAiThinkingLevel.HIGH,
            ((GoogleGenAiChatOptions) p.options("gemini-3.8-flash", ThinkingConfig.enabledEffort("high"))).getThinkingLevel());
    assertEquals(GoogleGenAiThinkingLevel.MINIMAL,
            ((GoogleGenAiChatOptions) p.options("gemini-3.5-flash-lite", ThinkingConfig.enabledEffort("minimal"))).getThinkingLevel());
    assertThrows(IllegalArgumentException.class, () -> p.options("gemini-3.8-flash", ThinkingConfig.disabled()));
    assertThrows(IllegalArgumentException.class, () -> p.options("gemini-3.8-flash", ThinkingConfig.enabledEffort("minimal")));
    assertThrows(IllegalArgumentException.class, () -> p.options("gemini-4-neon", ThinkingConfig.enabledEffort("xhigh")));
}
```

- [ ] **Step 2: 跑红**　Run: `mvn -pl springai-code-tui -am test -Dtest='ProviderThinkingOptionsTest' -Dsurefire.failIfNoSpecifiedTests=false`　Expected: FAIL（默认实现返回 `unsupported()`，`effortValues()` 为空）。

- [ ] **Step 3: 实现**：`thinkingCapabilities` 按全局约束的两张档位表返回 `ThinkingCapabilities.effort(false, levels)`（先 `validate(config)`）；
  `options(modelId, config)`：`DEFAULT` → 复用 `options(modelId)`；`ENABLED` → `.thinkingLevel(GoogleGenAiThinkingLevel.valueOf(config.effort().toUpperCase(Locale.ROOT)))`。注释写明 `xhigh` 不暴露的原因（Spring AI 枚举无该值，引 spec §1）。

- [ ] **Step 4: 跑绿**　Run: 同 Step 2　Expected: PASS。

---

### Task 4: 视觉名单 / 窗口表 / 图像档

**Files:**
- Modify: `agent/media/VisionModels.java`（`VISION_PREFIXES` 末尾追加五个精确 id，注释写明为什么不用宽前缀 `gemini-`：embedding/TTS/Live 同前缀）
- Modify: `agent/compaction/ModelContextWindows.java`（`BUILT_INS` 追加 `gemini:` 五项，注释带官方出处与日期）
- Modify: `agent/media/ImageProfile.java`（新增 `GEMINI` 枚举常量 + `forProvider` 的 `case "gemini"`）
- Modify: `agent/llm/GeminiProvider.java`（覆写 `capabilities(String)` → `new ModelCapabilities(VisionModels.supportsImage(modelId), false)`，与 `OpenAiProvider` 同形）
- Test: `agent/media/VisionModelsTest.java`、`agent/compaction/ModelContextWindowsTest.java`、`agent/media/ImageProfileTest.java`（各追加一个用例）；`agent/llm/ProviderCapabilitiesTest.java`（追加：`new GeminiProvider("k").capabilities("gemini-3.8-flash").supportsImageInput()` 为 true、`capabilities("gemini-embedding-2").supportsImageInput()` 为 false、`supportsVideoInput()` 恒 false）

- [ ] **Step 1: 写失败测试**

```java
// VisionModelsTest
@Test void geminiChatModelsSupportImageButNonChatIdsDoNot() {
    for (String id : List.of("gemini-3.8-flash", "gemini-4-carbon", "gemini-4-neon", "gemini-helium", "gemini-3.5-flash-lite")) {
        assertTrue(VisionModels.supportsImage(id), id);
    }
    assertFalse(VisionModels.supportsImage("gemini-embedding-2"), "名单按精确 id，不按宽前缀 gemini-");
    assertFalse(VisionModels.supportsImage("gemini-3.6-flash"), "未核实窗口/模态的模型不进名单");
}
// ModelContextWindowsTest
@Test void geminiWindowsAreBuiltIn() {
    ModelContextWindows w = ModelContextWindows.parse(null, ModelContextWindows.DEFAULT_UNKNOWN_WINDOW);
    for (String id : List.of("gemini-3.8-flash", "gemini-4-carbon", "gemini-4-neon", "gemini-helium", "gemini-3.5-flash-lite")) {
        assertEquals(1_048_576L, w.resolve("gemini", id), id);
    }
    assertEquals(128_000L, w.resolve("gemini", "gemini-3.6-flash"), "未核实的模型落保守兜底");
}
// ImageProfileTest
@Test void geminiUsesTileFormulaFromOfficialDocs() {
    assertEquals(258L, ImageProfile.GEMINI.estimateTokens(384, 384));     // 两边 ≤384：固定 258
    assertEquals(258L, ImageProfile.GEMINI.estimateTokens(200, 100));
    assertEquals(1_548L, ImageProfile.GEMINI.estimateTokens(960, 540));   // 官方例：crop 360 → 3×2 tile × 258
    assertEquals(2048, ImageProfile.GEMINI.maxEdge());
    assertSame(ImageProfile.GEMINI, ImageProfile.forProvider("gemini"));
}
```

- [ ] **Step 2: 跑红**　Run: `mvn -pl springai-code-tui -am test -Dtest='VisionModelsTest,ModelContextWindowsTest,ImageProfileTest' -Dsurefire.failIfNoSpecifiedTests=false`　Expected: 编译失败（`GEMINI` 不存在）；把该行临时去掉后仍是断言红。

- [ ] **Step 3: 实现**：`GEMINI(2048)` 的 `estimateTokens`：`if (w <= 384 && h <= 384) return 258; long crop = Math.max(1L, Math.min(w, h) / 1.5 取整); return ceilDiv(w, crop) * ceilDiv(h, crop) * 258;`
  （注意整数运算：`Math.max(1L, (long) (Math.min(w, h) / 1.5))`）；javadoc 标「官方文档公式，未实测」并附 960×540 示例。

- [ ] **Step 4: 跑绿**　Run: 同 Step 2　Expected: PASS。

---

### Task 5: 注册到 ProviderRegistry + 重试判据

**Files:**
- Modify: `CodeTuiApplication.java:224,227`（无 key 提示文案追加 ` / GEMINI_API_KEY`）、`CodeTuiApplication.java:362-369`（在 `openai` 之后、`opencode-go` 之前加 `wrap(new GeminiProvider(env.get("GEMINI_API_KEY"), env.get("GEMINI_BASE_URL"), env.get("GEMINI_MODELS"), env.get("GEMINI_PROXY")), usageAccumulator, idleTimeout)`）
- Modify: `agent/llm/RetryPolicy.java:315-321`（`OpenAIServiceException` 分支之后加 `ApiException` 分支）、`agent/llm/LlmProvider.java:20`（javadoc 的 provider 列表加 `gemini`）
- Test: Create `springai-code-tui/src/test/java/io/github/javaside/springai/codetui/CodeTuiApplicationGeminiProviderTest.java`；Modify `agent/llm/RetryPolicyTest.java`

**Interfaces:**
- Consumes: Task 2 的四参构造器。
- Produces: 注册表第 6 位 provider id 为 `gemini`（仅 `GEMINI_API_KEY` 配置时 available）。

- [ ] **Step 1: 写失败测试**

```java
// CodeTuiApplicationGeminiProviderTest（同包，createProviderRegistry 是包私有）
@Test void geminiKeyOnly_activatesGeminiWithDefaultModel() {
    ProviderRegistry r = CodeTuiApplication.createProviderRegistry(tempDir(), Map.of("GEMINI_API_KEY", "k"));
    assertEquals("gemini", r.active().id());
    assertEquals("gemini-3.8-flash", r.activeModelId());
}
@Test void providerOrder_putsGeminiAfterOpenAiBeforeGateway() {
    ProviderRegistry r = CodeTuiApplication.createProviderRegistry(tempDir(), Map.of("DEEPSEEK_API_KEY", "k"));
    assertEquals(List.of("deepseek", "zhipu", "qwen", "anthropic", "openai", "gemini", "opencode-go"),
            r.allProviders().stream().map(LlmProvider::id).toList());
}
// RetryPolicyTest
@Test void geminiApiException_429And5xxAreTransient() {
    assertTrue(RetryPolicy.shouldRetry(wrapped(new ApiException(429, "RESOURCE_EXHAUSTED", "quota"))));
    assertTrue(RetryPolicy.shouldRetry(wrapped(new ApiException(503, "UNAVAILABLE", "overloaded"))));
}
@Test void geminiApiException_other4xxAreRedLine() {
    assertFalse(RetryPolicy.shouldRetry(wrapped(new ApiException(400, "INVALID_ARGUMENT", "bad"))));
    assertFalse(RetryPolicy.shouldRetry(wrapped(new ApiException(401, "UNAUTHENTICATED", "key"))));
    assertFalse(RetryPolicy.shouldRetry(wrapped(new ApiException(403, "PERMISSION_DENIED", "denied"))));
}
private static Throwable wrapped(ApiException e) {   // 模块的包装形状：RuntimeException("Failed to generate content", e)
    return new RuntimeException("Failed to generate content", e);
}
```

- [ ] **Step 2: 跑红**　Run: `mvn -pl springai-code-tui -am test -Dtest='CodeTuiApplicationGeminiProviderTest,RetryPolicyTest' -Dsurefire.failIfNoSpecifiedTests=false`　Expected: FAIL（注册表里没有 gemini；`shouldRetry` 对 429/503 返回 false）。

- [ ] **Step 3: 实现**：`RetryPolicy.shouldRetry` 新增分支 `if (t instanceof ApiException api) { int code = api.code(); if (code >= 500 || code == 429) transientFailure = true; else if (code >= 400) return false; }`，注释与 OpenAI 分支同口径（Gemini 原生模块把 ApiException 包成 RuntimeException，沿 cause 链才看得见）。

- [ ] **Step 4: 跑绿**　Run: 同 Step 2　Expected: PASS。

---

### Task 6: 线级测试（本地端点，无 key 无外网）

**Files:**
- Test: Create `springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/llm/GeminiProviderWireTest.java`

**Interfaces:**
- Consumes: Task 2/3 的 `GeminiProvider`；`UsageRecordingChatModel(ChatModel, TokenUsageAccumulator)`（`agent/llm`）、`TokenUsageAccumulator`（`agent/session`，`snapshot().promptTokens()/completionTokens()`）。
- Produces: 无生产代码；若线级测试暴露模块/SDK 的真实形状与假设不符，**先回写 spec §2 再改测试**。

- [ ] **Step 1: 写测试**（`com.sun.net.httpserver.HttpServer` 绑 `127.0.0.1:0`；`@TempDir` 给 AutoMemoryTools 用）

```java
@Test void baseUrlOverrideAndApiKeyHeader(@TempDir Path tmp) {
    // provider = new GeminiProvider("test-key", "http://127.0.0.1:" + port, null)
    // server 对 :generateContent 回 {"candidates":[{"content":{"role":"model","parts":[{"text":"pong"}]},"finishReason":"STOP"}],
    //   "usageMetadata":{"promptTokenCount":3,"candidatesTokenCount":1,"totalTokenCount":4}}
    // chatModel().call(new Prompt("ping", provider.options("gemini-3.8-flash")))
    assertEquals("pong", response.getResult().getOutput().getText());
    assertTrue(recordedPath.startsWith("/v1beta/models/gemini-3.8-flash:generateContent"));
    assertEquals("test-key", recordedHeaders.getFirst("x-goog-api-key"));
}
@Test void trailingSlashBaseUrlIsNormalisedBySdk() { /* baseUrl 带 "/" → recordedPath 仍以 "/v1beta/models/" 开头且不含 "//" */ }
@Test void streamingFunctionCallKeepsThoughtSignatureAndUsage() {
    // server 对 :streamGenerateContent 回两帧 SSE（data: {json}）：
    //   帧1 candidates[0].content.parts[0] = {"functionCall":{"name":"get_weather","args":{"city":"北京"}},"thoughtSignature":"c2ln"}
    //       usageMetadata 同上；帧2 finishReason STOP + 空 parts
    // 经 new UsageRecordingChatModel(provider.chatModel(), accumulator).stream(prompt).collectList().block()
    // 聚合后找到 ToolCallPart：payload().kind() == GoogleGenAiChatModel.PAYLOAD_THOUGHT_SIGNATURE、payload().data() == "c2ln"
    assertEquals(3L, accumulator.snapshot().promptTokens());
    assertEquals(1L, accumulator.snapshot().completionTokens());
}
@Test void realToolSchemasConvertToFunctionDeclarations(@TempDir Path tmp) {
    // tools = ToolCallbacks.from(AutoMemoryTools.builder().memoriesDir(tmp).build()) + 一个本地 @Tool 类
    //   （参数含嵌套 record、List<String>、Map<String,String>、enum——压 JsonSchemaConverter 的 $ref/anyOf 路径）
    // 发一次请求后解析记录的请求体：tools[0].functionDeclarations 的 name 集合 == 全部工具名，且每项 parameters.type == "OBJECT"
}
@Test void cancelReturnsPromptlyWhileServerStalls() {
    // server 发一帧后挂住；subscribe 后 dispose；断言 dispose 100ms 内返回且未抛（代价见 spec §4.3，写进类注释）
}
```

- [ ] **Step 2: 跑**　Run: `mvn -pl springai-code-tui -am test -Dtest='GeminiProviderWireTest' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: 首次运行大概率红——SSE 帧格式/路径查询串与假设不符时，打印记录到的真实请求（路径、头、体）回写 spec §2，再修测试夹具。**不许为了让测试绿而放宽断言。**

- [ ] **Step 3: 变异测试**：把 `RetryPolicy` 的 `ApiException` 分支改成恒 `false`，`RetryPolicyTest` 必须变红；改回并确认 `git diff` 干净。

---

### Task 7: 文档同步 + 真机冒烟

**Files:**
- Modify: `springai-code-tui/src/package/bin/config.env.example`（key 段加 `#GEMINI_API_KEY=`；base-url 段加 `#GEMINI_BASE_URL=https://generativelanguage.googleapis.com`（注释：主机根，不含 `/v1beta`）与 `#GEMINI_PROXY=http://127.0.0.1:7890`；模型清单段加 `#GEMINI_MODELS=gemini-3.8-flash,gemini-4-carbon,gemini-4-neon,gemini-helium,gemini-3.5-flash-lite`）
- Modify: `springai-code-tui/README.md:3,121,165-173`（七家；key 示例加 `GEMINI_API_KEY`）
- Modify: `springai-code-tui/docs/implementation-map.md:16,91,94,105-111`（「6 个」→「7 个」；顺序行加 `→ GeminiProvider`；差异表加一行：原生 SDK、流式阻塞、思考不可关、ApiException 判据）
- Create: `springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/llm/GeminiRealStreamingToolCallSmokeTest.java`

- [ ] **Step 1: 改三处文档**（逐条 `git grep -n -i "opencode-go"` 复核没有漏掉枚举 provider 的句子；`.example` 后缀别漏）

- [ ] **Step 2: 写真机冒烟 `GeminiRealStreamingToolCallSmokeTest`**（镜像 `QwenRealStreamingToolCallSmokeTest`：双门控、`WeatherTool`、`ChatClient.builder(p.chatModel()).defaultTools(tool)`、流式 + `.options(p.options(p.defaultModel()).mutate())`），
  多加一个用例 `secondTurnReplaysThoughtSignature`：把第一轮的 assistant tool-call 消息（含 payload 的 parts 原样）与 tool result 拼回第二轮 Prompt 再发一次，断言不抛 400 且有非空回答（验证签名回放）。

- [ ] **Step 3: 确认 key 与网络路径已就绪**（只看变量名，不打印值）：`source ~/.secrets; env | grep -o -E "^(GEMINI_[A-Z_]+|CODETUI_LIVE_TESTS)="`。
  有 `GEMINI_API_KEY` 且（`GEMINI_PROXY` 或 `GEMINI_BASE_URL` 任一存在）→ 跑：
  `CODETUI_LIVE_TESTS=1 mvn -pl springai-code-tui -am test -Dtest='GeminiRealStreamingToolCallSmokeTest' -Dsurefire.failIfNoSpecifiedTests=false`　Expected: PASS。
  缺任一条件 → 停在这里向用户要，不要用别家的 key 或端点代替。

---

### Task 8: 收尾验证与合并

- [ ] **Step 1: 全量**　Run: `mvn -pl springai-code-tui -am clean test`　Expected: `BUILD SUCCESS`，0 Failures/Errors。
- [ ] **Step 2: 依赖实测**　Run: `mvn -pl springai-code-tui -am dependency:tree -Dincludes=com.squareup.okhttp3,org.jetbrains.kotlin,com.google.guava`　把 okhttp 实际解析版本写进 spec §6（替换「以实测为准」）。
- [ ] **Step 3: 打包**　Run: `mvn -DskipTests package`　Expected: `BUILD SUCCESS`；记录 `target/*-dist.tar.gz` 体积变化。
- [ ] **Step 4: 提交 2**

```bash
git add springai-code-tui/pom.xml springai-code-tui/src springai-code-tui/README.md springai-code-tui/docs/implementation-map.md docs/superpowers/specs/2026-12-22-gemini-provider-design.md docs/superpowers/plans/2026-12-22-gemini-provider.md
git commit -m "feat: code-tui 接入 Google Gemini——内置 GeminiProvider（gemini-3.8-flash 默认）与思考/视觉/窗口/重试四条链路"
```

- [ ] **Step 5: 合并**　Run: `git switch main && git merge --no-ff feature/gemini-provider -m "merge: feature/gemini-provider —— Spring AI 2.1.1 升级 + Gemini 内置 provider"`　Expected: 无冲突，工作区仍只剩用户那两个未提交改动。
- [ ] **Step 6: 向用户汇报**：两次提交的 hash、全量测试数、打包结果、真机冒烟结论（跑了/未跑及原因）、遗留（xhigh 未暴露、取消语义、会话回放需长测）。
