package io.github.javaside.springai.codetui.agent.llm;

import com.google.genai.Client;
import com.google.genai.types.ClientOptions;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.HttpRetryOptions;
import io.github.javaside.springai.codetui.agent.media.ModelCapabilities;
import io.github.javaside.springai.codetui.agent.media.VisionModels;
import io.github.javaside.springai.codetui.agent.thinking.ThinkingCapabilities;
import io.github.javaside.springai.codetui.agent.thinking.ThinkingConfig;
import io.github.javaside.springai.codetui.agent.thinking.ThinkingMode;
import okhttp3.Credentials;
import okhttp3.OkHttpClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.google.genai.GoogleGenAiChatModel;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;
import org.springframework.ai.google.genai.common.GoogleGenAiThinkingLevel;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Google Gemini provider（Spring AI 2.1.1 {@code spring-ai-google-genai}，底层 google-genai SDK 2.7.0）。
 * key 缺失即 unavailable。
 *
 * <p><b>为什么走原生 Gemini API 而不是 Google 的 OpenAI 兼容层</b>：兼容层对文本 part 上的
 * thought signature 不透传、Google 自标 beta，而且程序里的视觉/窗口/思考档位都识别不了 {@code gemini-} 模型名
 * （取舍与证据见 {@code docs/superpowers/specs/2026-12-22-gemini-provider-design.md} §3）。
 *
 * <p><b>三个必须知道的坑</b>：
 * <ul>
 *   <li>模块 options 的默认 model 是 {@code gemini-2.5-flash}（Google 已弃用并自动改路由）——
 *       {@link #options(String)} 每请求显式带 model，绝不依赖模块默认。</li>
 *   <li><b>模块的流式是阻塞的</b>：{@code GoogleGenAiChatModel.stream} 在订阅线程上同步迭代
 *       {@code ResponseStream}，自己不做 subscribeOn，取消时也不 close 底层流。code-tui 主流水线本就
 *       {@code subscribeOn(boundedElastic)}（见 CodingAgent），TUI 不受影响；Esc 后订阅立即 dispose，
 *       但后台线程会把这一条响应读完才回池（该响应的 token 照常计费）。所以 read 超时必须设——
 *       没有它，一条挂死的连接会永久占住一个 boundedElastic 线程。</li>
 *   <li>模块把 SDK 的 {@code ApiException} 包成 {@code RuntimeException("Failed to generate content", e)}，
 *       而模块级 RetryTemplate 只认 TransientAiException——重试完全交给 code-tui 自己的
 *       {@link RetryPolicy#shouldRetry}（沿 cause 链识别 ApiException）。</li>
 *   <li>google-genai SDK 还自带一层 RetryInterceptor（默认 5 次、指数退避到 60s，408/429/5xx 与 IOException
 *       都重试）：叠在上面会让一次挂死的读超时拖到 5×300s 才交还给 RetryPolicy。{@link #httpOptions} 里把
 *       attempts 钉成 1（=不重试），整个链路只有 RetryPolicy 一层重试。</li>
 * </ul>
 */
public final class GeminiProvider implements LlmProvider {

    // 2026-12-22 官方模型页 + 思考指南核实（窗口、档位、弃用清单见设计文档 §2.4）。gemini-3.6-flash /
    // gemini-3.1-flash-lite 的窗口未在官方页核实，不进内置清单（用户可经 GEMINI_MODELS 自配）；
    // 预览版、已弃用的 2.5 系与 gemini-4-argon 不收。
    private static final List<ModelOption> MODELS = List.of(
            new ModelOption("gemini-3.8-flash",      "gemini-3.8-flash",      "主力 · Gemini 3.8 Flash · 日常编码/agent · 默认"),
            new ModelOption("gemini-4-carbon",       "gemini-4-carbon",       "旗舰 · 最强推理 · 复杂软件工程"),
            new ModelOption("gemini-4-neon",         "gemini-4-neon",         "Gemini 4 Neon · 前沿智能 · 出稿快"),
            new ModelOption("gemini-helium",         "gemini-helium",         "快 · 高并发 · 并行子 agent"),
            new ModelOption("gemini-3.5-flash-lite", "gemini-3.5-flash-lite", "最便宜 · 高吞吐"));

    private static final LlmTimeouts TIMEOUTS = LlmTimeouts.fromEnv();

    /** 显式钉住的 Gemini API 路径版本（理由见 chatModel 内注释）。 */
    private static final String API_VERSION = "v1beta";

    // 思考档位（2026-12-22 官方思考指南）：官方表里带 minimal 的两个内置模型；其余与未知模型走保守的 low/medium/high
    // （这三档是表里所有 Gemini 3/4 模型的交集）。xhigh 不暴露，原因见 thinkingCapabilities。
    private static final Set<String> MINIMAL_CAPABLE = Set.of("gemini-helium", "gemini-3.5-flash-lite");
    private static final List<String> LEVELS = List.of("low", "medium", "high");
    private static final List<String> LEVELS_WITH_MINIMAL = List.of("minimal", "low", "medium", "high");

    private final String apiKey;
    private final String baseUrl;            // 空→SDK 内置默认主机；配了→主机根（/v1beta 由 SDK 自动追加）
    private final List<ModelOption> models;  // GEMINI_MODELS 解析结果；未配置=内置 MODELS
    private final String proxyRaw;           // GEMINI_PROXY 原文；到 chatModel() 才解析——配错只影响 Gemini 自己，
                                             // 不能在装配期把七家一起拖崩（createProviderRegistry 急切构造全部 provider）
    private volatile ChatModel chatModel;

    public GeminiProvider(String apiKey) {
        this(apiKey, null, null, null);
    }

    public GeminiProvider(String apiKey, String baseUrl, String modelsEnv) {
        this(apiKey, baseUrl, modelsEnv, null);
    }

    public GeminiProvider(String apiKey, String baseUrl, String modelsEnv, String proxy) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.baseUrl = stripVersionSegment(baseUrl);
        this.models = ModelListEnv.parse(modelsEnv, MODELS);
        this.proxyRaw = proxy;
    }

    /**
     * 喂给 SDK 的 {@code HttpOptions}：API 版本显式钉 v1beta（SDK 默认 v1 是 GA 子集，而思考档位、thought signature、
     * Gemini 4 与 -preview 模型在 Google 文档里全在 v1beta；也免得 SDK 升级时默认值漂移把用户悄悄换端点），
     * SDK 自身重试钉成 1 次尝试（理由见类注释）。{@code timeout} 刻意不设：SDK 2.7.0 把它按次套在
     * read/connect/write 三个超时上（不是整条请求的总时长），设了会把 connect 也抬到 300s——超时一律由
     * {@link #httpClient} 的 OkHttpClient 负责。
     *
     * @param baseUrl 已归一到主机根的地址；空串表示用 SDK 内置主机
     */
    static HttpOptions httpOptions(String baseUrl) {
        var builder = HttpOptions.builder()
                .apiVersion(API_VERSION)
                .retryOptions(HttpRetryOptions.builder().attempts(1).build());
        if (!baseUrl.isEmpty()) {
            builder.baseUrl(baseUrl);
        }
        return builder.build();
    }

    /**
     * 把 {@code GEMINI_BASE_URL} 归一到主机根：去掉尾斜杠与末尾的版本段（{@code /v1}、{@code /v1beta}、{@code /v1alpha}）。
     *
     * <p>为什么要容忍版本段：中转站普遍按 OpenAI 习惯被写成 {@code https://host/v1}，而 Gemini 的 API 版本
     * 由本类统一钉在 v1beta（见 {@link #API_VERSION}）——不去掉就会拼出 {@code /v1/v1beta/models/...} 被 404
     * （2026-12-22 真机踩到）。用户照抄 Google 文档写成 {@code .../v1beta} 同理。
     */
    static String stripVersionSegment(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return "";
        }
        String url = baseUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        String lower = url.toLowerCase(Locale.ROOT);
        for (String version : new String[]{"/v1beta", "/v1alpha", "/v1"}) {
            if (lower.endsWith(version)) {
                return url.substring(0, url.length() - version.length());
            }
        }
        return url;
    }

    @Override public String id() { return "gemini"; }

    @Override public boolean available() { return !apiKey.isBlank(); }

    @Override
    public ChatModel chatModel() {
        if (!available()) {
            throw new IllegalStateException("Gemini 不可用：未配置 GEMINI_API_KEY");
        }
        ChatModel m = chatModel;
        if (m == null) {
            // 代理在这里才解析：配错（socks、缺端口…）只让 Gemini 自己报错，不在装配期拖崩其他六家。
            GeminiProxy proxy = GeminiProxy.parse(proxyRaw).orElse(null);
            // 超时与代理都落在自建的 OkHttpClient 上（SDK 经 ClientOptions.customHttpClient 接管，克隆时保留我们的
            // 拦截器并追加它自己的重试拦截器——后者已在 httpOptions 里关成 1 次尝试）。
            var clientBuilder = Client.builder()
                    .apiKey(apiKey)
                    .clientOptions(ClientOptions.builder()
                            .customHttpClient(httpClient(TIMEOUTS, proxy)).build())
                    .httpOptions(httpOptions(baseUrl));   // API 版本钉 v1beta + SDK 重试关闭，理由见该方法
            m = GoogleGenAiChatModel.builder()
                    .genAiClient(clientBuilder.build())
                    .options((GoogleGenAiChatOptions) options(defaultModel()))
                    .build();
            chatModel = m;
        }
        return m;
    }

    @Override
    public ChatOptions options(String modelId) {
        return GoogleGenAiChatOptions.builder().model(modelId).build();
    }

    /**
     * Gemini 3/4 思考恒开：官方档位表没有 off，minimal 只是「近关」→ {@code supportsDisable} 恒 false。
     * xhigh（官方表里 gemini-4-neon / gemini-helium / gemini-4-hydrogen 支持）不暴露：Spring AI 2.1.1 的
     * {@link GoogleGenAiThinkingLevel} 只有 MINIMAL/LOW/MEDIUM/HIGH，也没有透传原生 thinkingConfig 的口子。
     * 未知模型（{@code GEMINI_MODELS} 自配）保守给 low/medium/high——这三档是表里所有 Gemini 3/4 模型的交集。
     */
    @Override
    public ThinkingCapabilities thinkingCapabilities(String modelId) {
        boolean minimalCapable = modelId != null
                && MINIMAL_CAPABLE.contains(modelId.trim().toLowerCase(Locale.ROOT));
        return ThinkingCapabilities.effort(false, minimalCapable ? LEVELS_WITH_MINIMAL : LEVELS);
    }

    @Override
    public ChatOptions options(String modelId, ThinkingConfig config) {
        thinkingCapabilities(modelId).validate(config);
        if (config.mode() == ThinkingMode.DEFAULT) {
            return options(modelId);   // 不设 thinkingLevel：走模型默认档
        }
        // DISABLED 已被 validate 否决（supportsDisable=false），到这里只会是 ENABLED + effort
        return GoogleGenAiChatOptions.builder().model(modelId)
                .thinkingLevel(GoogleGenAiThinkingLevel.valueOf(config.effort().toUpperCase(Locale.ROOT)))
                .build();
    }

    /**
     * 自建 OkHttpClient：connect 固定 30s，read/write 取 {@link LlmTimeouts}（默认 300s），
     * <b>callTimeout 刻意不设</b>（OkHttp 的 0 即禁用总时长——与 {@link OpenAiTimeouts} 的 {@code request=ZERO}
     * 同一策略：流式回合不被墙钟砍断，相邻 chunk 的空闲兜底交给 StreamIdleTimeoutProvider）。
     * read 为什么必须设见类注释：模块的阻塞读不响应 Reactor 取消，只能靠它把挂死的线程放回来。
     *
     * @param timeouts 连接/读超时来源
     * @param proxy    代理；null 表示不配（OkHttp 走系统默认）
     */
    static OkHttpClient httpClient(LlmTimeouts timeouts, GeminiProxy proxy) {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectTimeout(timeouts.connectTimeout())
                .readTimeout(timeouts.readTimeout())
                .writeTimeout(timeouts.readTimeout())
                // 应用层补丁：模块丢 functionResponse.id（见拦截器注释）；SDK 克隆 client 时会保留它
                .addInterceptor(new GeminiFunctionResponseIdInterceptor());
        if (proxy != null) {
            builder.proxy(proxy.proxy());
            if (proxy.username() != null) {
                String header = Credentials.basic(proxy.username(), proxy.password() == null ? "" : proxy.password());
                builder.proxyAuthenticator((route, response) -> response.request().newBuilder()
                        .header("Proxy-Authorization", header).build());
            }
        }
        return builder.build();
    }

    @Override public List<ModelOption> models() { return models; }

    @Override public String defaultModel() { return models.get(0).id(); }

    /**
     * 视觉能力按<b>模型</b>判定，不按 provider——同 OpenAI/Anthropic 的口径；名单与「未知即不支持」的
     * 理由见 {@link VisionModels}。视频本期不投递，即便 Gemini 本身支持。
     */
    @Override
    public ModelCapabilities capabilities(String modelId) {
        return new ModelCapabilities(VisionModels.supportsImage(modelId), false);
    }
}
