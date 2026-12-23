package io.github.javaside.springai.codetui.agent.llm;

import io.github.javaside.springai.codetui.agent.media.ModelCapabilities;
import io.github.javaside.springai.codetui.agent.media.VisionModels;
import io.github.javaside.springai.codetui.agent.thinking.ThinkingCapabilities;
import io.github.javaside.springai.codetui.agent.thinking.ThinkingConfig;
import io.github.javaside.springai.codetui.agent.thinking.ThinkingMode;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;

import java.util.List;

/**
 * OpenAI provider（Spring AI 2.0 spring-ai-openai）。key 缺失即 unavailable。
 *
 * <p>构建（已实测网络无关）：key/base-url 直接设在 {@link OpenAiChatOptions} builder 上，baseUrl 为空时
 * 用框架内置默认（{@code https://api.openai.com}），配了则覆盖；{@code OpenAiChatModel.build()} 自派生 client。
 */
public final class OpenAiProvider implements LlmProvider {

    // 2026-10-19 上线 GPT-6.1 Sol（官方现 Default 标签）：近 Astra 性能、$2/$10 一代五分之一价；
    // 2026-09-22 上线 GPT-6 Luna：$0.1/$0.5 便宜快档，视觉 + effort 六档含 none。
    // 被取代的 gpt-6-sol 不接（与 6.1 同价且更旧，其模型页自指 6.1 为更新版）。
    // 2026-09-03 发布 GPT-6 Astra（官方模型页：1.05M 上下文 / 128K 输出 / 文本+图像输入 / effort 五档
    // low..max 无 none）。分阶段开放中：key 无 early access 会直接报模型不可用，届时 /model 切回 5.6 家族。
    // 2026-11-17 发布 GPT-6.2 Astra/Sol（1.05M/128K，专业输出与计算机操作增强、价更低：Astra $8/$40、
    // Sol $2/$10——Sol 定位日常主力）；2026-10-29 发布 GPT-6.1 Terra（$1/$5，比 6.1-sol 便宜 50%，
    // 面向 agent 高并发）。默认改 gpt-6.2-sol（官方定位 go-to model；Astra 留给最难任务）。
    // 2026-12-11 发布 GPT-6.3 Astra（官方模型页标 Latest：1.05M 上下文 / 128K 输出 / 文本+图像+音频输入 /
    // effort 五档 low..max 无 none / $8·$40）。默认仍是 gpt-6.2-sol：官方 go-to 定位未变且价格是它的 1/4
    // （2026-12-22 用户拍板）；gpt-6.3-astra 紧跟默认作旗舰。同期的 gpt-6-rosalind（限批准研究客户）、
    // gpt-6.2-cyber（受限安全模型）、Healthcare 配置都不是通用编码模型，不收。
    // 内置清单里没有 id 在 API 弃用表上（2026-12-22 核对 /docs/deprecations）；GPT-5.6 Sol/Terra 12-23
    // 只是从 ChatGPT 产品下线，API 不受影响——GPT-5.x 全部保留作回退。
    // 2026-07-09 发布 GPT-5.6 家族（新命名：数字=代，Sol/Terra/Luna=能力档）。
    // 裸 gpt-5.6 别名路由到 Sol；要确定性路由用带后缀的显式 id。旧 gpt-5.5/5.4 保留作回退。
    private static final List<ModelOption> MODELS = List.of(
            new ModelOption("gpt-6.2-sol",   "gpt-6.2-sol",   "主力 · GPT-6.2 · 日常编码/agent · 默认"),
            new ModelOption("gpt-6.3-astra", "gpt-6.3-astra", "旗舰 · GPT-6.3 · 最难项目"),
            new ModelOption("gpt-6.2-astra", "gpt-6.2-astra", "上代旗舰 · GPT-6.2"),
            new ModelOption("gpt-6.1-sol",   "gpt-6.1-sol",   "GPT-6.1 Sol · 近 Astra 性能，1/5 价"),
            new ModelOption("gpt-6.1-terra", "gpt-6.1-terra", "均衡 · agent 高并发 · 六档可关"),
            new ModelOption("gpt-6-astra",  "gpt-6-astra",  "更早旗舰 · GPT-6"),
            new ModelOption("gpt-5.6-sol",   "gpt-5.6-sol",   "旧旗舰 · 复杂推理/编码/安全"),
            new ModelOption("gpt-5.6-terra", "gpt-5.6-terra", "均衡 · 中档"),
            new ModelOption("gpt-6-luna",   "gpt-6-luna",   "快 · 便宜 · GPT-6"),
            new ModelOption("gpt-5.6-luna",  "gpt-5.6-luna",  "快 · 便宜"),
            new ModelOption("gpt-5.5", "gpt-5.5", "上一代旗舰"),
            new ModelOption("gpt-5.4", "gpt-5.4", "上一代 · 快"));

    private static final LlmTimeouts TIMEOUTS = LlmTimeouts.fromEnv();

    private final String apiKey;
    private final String baseUrl;            // 空→框架内置默认；配了→覆盖
    private final List<ModelOption> models;   // OPENAI_MODELS 解析结果；未配置=内置 MODELS
    private volatile ChatModel chatModel;

    public OpenAiProvider(String apiKey) {
        this(apiKey, null);
    }

    public OpenAiProvider(String apiKey, String baseUrl) {
        this(apiKey, baseUrl, null);
    }

    public OpenAiProvider(String apiKey, String baseUrl, String modelsEnv) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.baseUrl = (baseUrl == null || baseUrl.isBlank()) ? "" : baseUrl.trim();
        this.models = ModelListEnv.parse(modelsEnv, MODELS);
    }

    @Override public String id() { return "openai"; }

    @Override public boolean available() { return !apiKey.isBlank(); }

    @Override
    public ChatModel chatModel() {
        if (!available()) {
            throw new IllegalStateException("OpenAI 不可用：未配置 OPENAI_API_KEY");
        }
        ChatModel m = chatModel;
        if (m == null) {
            // 超时必须设在 SDK client 的 ClientOptions 上（见 OpenAiTimeouts）；apiKey/baseUrl 也随 client。
            // 流式走 async client、阻塞（子 agent）走 sync client——两个都要带超时，否则流式仍吃 SDK 默认 60s/10min。
            com.openai.core.Timeout timeout = OpenAiTimeouts.of(TIMEOUTS);
            var syncB = com.openai.client.okhttp.OpenAIOkHttpClient.builder().apiKey(apiKey).timeout(timeout);
            var asyncB = com.openai.client.okhttp.OpenAIOkHttpClientAsync.builder().apiKey(apiKey).timeout(timeout);
            if (!baseUrl.isEmpty()) {   // 空→SDK 内置默认 https://api.openai.com/v1
                syncB.baseUrl(baseUrl);
                asyncB.baseUrl(baseUrl);
            }
            m = OpenAiChatModel.builder()
                    .openAiClient(syncB.build())
                    .openAiClientAsync(asyncB.build())
                    .options(OpenAiChatOptions.builder().model(defaultModel())
                            .timeout(OpenAiTimeouts.CHAT_OPTIONS_TOTAL_TIMEOUT).build())
                    .build();
            chatModel = m;
        }
        return m;
    }

    @Override
    public ChatOptions options(String modelId) {
        return OpenAiChatOptions.builder().model(modelId)
                .timeout(OpenAiTimeouts.CHAT_OPTIONS_TOTAL_TIMEOUT).build();
    }

    @Override
    public ThinkingCapabilities thinkingCapabilities(String modelId) {
        // gpt-6.3-astra（2026-12-11 发布，官方模型页）同口径：effort 五档 low..max，档位表无 none → 不支持关闭。
        // gpt-6.2-astra / gpt-6.2-sol（2026-11-17，官方模型页）与 gpt-6-astra / gpt-6.1-sol 同口径：
        // reasoning.effort 五档 low..max，档位表无 none → 不支持关闭（6.1-sol 页原文明说 none 与
        // minimal 均不支持，6.2 页同）。
        if ("gpt-6.3-astra".equals(modelId) || "gpt-6.2-astra".equals(modelId) || "gpt-6.2-sol".equals(modelId)
                || "gpt-6-astra".equals(modelId) || "gpt-6.1-sol".equals(modelId)) {
            return ThinkingCapabilities.effort(false, List.of("low", "medium", "high", "xhigh", "max"));
        }
        // gpt-6.1-terra（2026-10-29，官方模型页）：六档 none..max → 可关闭。
        // gpt-6-luna（官方模型页）：六档含 none → 可关闭，强度五档 low..max。
        if ("gpt-6.1-terra".equals(modelId) || "gpt-6-luna".equals(modelId)) {
            return ThinkingCapabilities.effort(true, List.of("none", "low", "medium", "high", "xhigh", "max"));
        }
        return ThinkingCapabilities.effort(true, List.of("low", "medium", "high"));
    }

    @Override
    public ChatOptions options(String modelId, ThinkingConfig config) {
        thinkingCapabilities(modelId).validate(config);
        if (config.mode() == ThinkingMode.DEFAULT) {
            return options(modelId);
        }
        String effort = config.mode() == ThinkingMode.DISABLED ? "none" : config.effort();
        return OpenAiChatOptions.builder().model(modelId).reasoningEffort(effort)
                .timeout(OpenAiTimeouts.CHAT_OPTIONS_TOTAL_TIMEOUT).build();
    }

    @Override public List<ModelOption> models() { return models; }

    @Override public String defaultModel() { return models.get(0).id(); }

    /**
     * 视觉能力按<b>模型</b>判定，不按 provider——同一家既有视觉模型也有纯文本模型。
     * 名单与「未知即不支持」的理由见 {@link VisionModels}。
     */
    @Override
    public ModelCapabilities capabilities(String modelId) {
        return new ModelCapabilities(VisionModels.supportsImage(modelId), false);
    }
}
