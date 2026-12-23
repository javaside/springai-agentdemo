package io.github.javaside.springai.codetui.agent.llm;

import io.github.javaside.springai.codetui.agent.thinking.ThinkingConfig;
import org.junit.jupiter.api.Test;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;
import org.springframework.ai.google.genai.common.GoogleGenAiThinkingLevel;
import org.springframework.ai.openai.OpenAiChatOptions;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProviderThinkingOptionsTest {

    @Test
    void defaultOptionsCarryNoThinkingOverrides() {
        assertNull(((OpenAiChatOptions) new OpenAiProvider("k").options("gpt-5.6-sol", ThinkingConfig.defaults())).getReasoningEffort());
        assertNull(((OpenAiChatOptions) new QwenProvider("k").options("qwen3.7-max", ThinkingConfig.defaults())).getExtraBody());
        assertNull(((OpenAiChatOptions) new ZhipuProvider("k").options("glm-5.2", ThinkingConfig.defaults())).getExtraBody());
        AnthropicChatOptions anthropic = (AnthropicChatOptions) new AnthropicProvider("k")
                .options("claude-opus-5", ThinkingConfig.defaults());
        assertNull(anthropic.getThinking());
        assertNull(anthropic.getOutputConfig());
    }

    @Test
    void openAiMapsEffortAndDisabled() {
        OpenAiProvider provider = new OpenAiProvider("k");
        assertEquals("high", ((OpenAiChatOptions) provider.options("gpt-5.6-sol",
                ThinkingConfig.enabledEffort("high"))).getReasoningEffort());
        assertEquals("none", ((OpenAiChatOptions) provider.options("gpt-5.6-sol",
                ThinkingConfig.disabled())).getReasoningEffort());
    }

    /** gpt-6-astra（2026-09-03 发布）：effort 5 档 low..max（官方档位无 none），不可关闭。 */
    @Test
    void openAiGpt6AstraFiveEffortLevelsAndCannotDisable() {
        OpenAiProvider provider = new OpenAiProvider("k");
        assertFalse(provider.thinkingCapabilities("gpt-6-astra").supportsDisable());
        assertEquals(List.of("low", "medium", "high", "xhigh", "max"),
                provider.thinkingCapabilities("gpt-6-astra").effortValues());
        assertEquals("max", ((OpenAiChatOptions) provider.options("gpt-6-astra",
                ThinkingConfig.enabledEffort("max"))).getReasoningEffort());
        assertThrows(IllegalArgumentException.class, () -> provider
                .options("gpt-6-astra", ThinkingConfig.disabled()));
        // gpt-5.6 保持三档可关闭——新模型接入不得漂移既有行为
        assertTrue(provider.thinkingCapabilities("gpt-5.6-sol").supportsDisable());
        assertEquals(List.of("low", "medium", "high"),
                provider.thinkingCapabilities("gpt-5.6-sol").effortValues());
    }

    /**
     * gpt-6.1-sol（2026-10-19 上线）：官方模型页原文明说 none 与 minimal 均不支持，
     * effort 五档 low..max——与 astra 同形状（那页只差价：6.1-sol 是 $2/$10）。
     */
    @Test
    void openAiGpt61SolFiveEffortLevelsAndCannotDisable() {
        OpenAiProvider provider = new OpenAiProvider("k");
        assertFalse(provider.thinkingCapabilities("gpt-6.1-sol").supportsDisable());
        assertEquals(List.of("low", "medium", "high", "xhigh", "max"),
                provider.thinkingCapabilities("gpt-6.1-sol").effortValues());
        assertThrows(IllegalArgumentException.class, () -> provider
                .options("gpt-6.1-sol", ThinkingConfig.disabled()));
    }

    /** gpt-6-luna（2026-09-22 上线）：官方模型页 effort 六档含 none，可关闭；强度五档 low..max。 */
    @Test
    void openAiGpt6LunaSixEffortLevelsAndCanDisable() {
        OpenAiProvider provider = new OpenAiProvider("k");
        assertTrue(provider.thinkingCapabilities("gpt-6-luna").supportsDisable(),
                "luna 官方档位含 none → 可关闭");
        // 档位表全量口径（与 terra 一致）：none + 五档强度。enabledEffort/disabled 的映射
        // 分别由下面两个 options 断言钉住，不靠 effortValues 的形状重复表达。
        assertEquals(List.of("none", "low", "medium", "high", "xhigh", "max"),
                provider.thinkingCapabilities("gpt-6-luna").effortValues());
        assertEquals("max", ((OpenAiChatOptions) provider.options("gpt-6-luna",
                ThinkingConfig.enabledEffort("max"))).getReasoningEffort());
        assertEquals("none", ((OpenAiChatOptions) provider.options("gpt-6-luna",
                ThinkingConfig.disabled())).getReasoningEffort());
    }

    @Test
    void qwenMapsToggleAndBudgetIntoExtraBody() {
        OpenAiChatOptions enabled = (OpenAiChatOptions) new QwenProvider("k")
                .options("qwen3.7-max", ThinkingConfig.enabledBudget(32768));
        assertEquals(Boolean.TRUE, enabled.getExtraBody().get("enable_thinking"));
        assertEquals(32768, enabled.getExtraBody().get("thinking_budget"));
        OpenAiChatOptions disabled = (OpenAiChatOptions) new QwenProvider("k")
                .options("qwen3.7-max", ThinkingConfig.disabled());
        assertEquals(Map.of("enable_thinking", false), disabled.getExtraBody());
    }

    @Test
    void qwenCoderNextAcceptsToggleButRejectsBudget() {
        QwenProvider provider = new QwenProvider("k");
        assertEquals(Map.of("enable_thinking", true), ((OpenAiChatOptions) provider
                .options("qwen3-coder-next", ThinkingConfig.enabledWithoutStrength())).getExtraBody());
        assertThrows(IllegalArgumentException.class, () -> provider
                .options("qwen3-coder-next", ThinkingConfig.enabledBudget(1024)));
    }

    @Test
    void zhipuGlm53CarriesEffortAndCannotDisable() {
        ZhipuProvider provider = new ZhipuProvider("k");
        OpenAiChatOptions options = (OpenAiChatOptions) provider
                .options("glm-5.3", ThinkingConfig.enabledEffort("max"));
        assertEquals(Map.of("type", "enabled"), options.getExtraBody().get("thinking"));
        assertEquals("max", options.getReasoningEffort());
        // 官方文档：glm-5.3 仅支持开启思考；档位 low/high/max。
        assertFalse(provider.thinkingCapabilities("glm-5.3").supportsDisable());
        assertEquals(List.of("low", "high", "max"), provider.thinkingCapabilities("glm-5.3").effortValues());
        assertThrows(IllegalArgumentException.class, () -> provider
                .options("glm-5.3", ThinkingConfig.disabled()));
        assertThrows(IllegalArgumentException.class, () -> provider
                .options("glm-5.3", ThinkingConfig.enabledEffort("medium")));
    }

    @Test
    void zhipuOnlyGlm52CarriesEffort() {
        ZhipuProvider provider = new ZhipuProvider("k");
        OpenAiChatOptions options = (OpenAiChatOptions) provider
                .options("glm-5.2", ThinkingConfig.enabledEffort("max"));
        assertEquals(Map.of("type", "enabled"), options.getExtraBody().get("thinking"));
        assertEquals("max", options.getReasoningEffort());
        assertThrows(IllegalArgumentException.class, () -> provider
                .options("glm-5.1", ThinkingConfig.enabledEffort("max")));
    }

    /**
     * 官方切换指南（2026-11-23）：glm-5.4 服务端映射三档 low/high/max，「关闭思考」也落到 low
     * ——与 glm-5.3 系同构：effort 不可禁用、非法档位拒绝。
     */
    @Test
    void zhipuGlm54CarriesEffortAndCannotDisable() {
        ZhipuProvider provider = new ZhipuProvider("k");
        OpenAiChatOptions options = (OpenAiChatOptions) provider
                .options("glm-5.4", ThinkingConfig.enabledEffort("max"));
        assertEquals(Map.of("type", "enabled"), options.getExtraBody().get("thinking"));
        assertEquals("max", options.getReasoningEffort());
        assertFalse(provider.thinkingCapabilities("glm-5.4").supportsDisable());
        assertEquals(List.of("low", "high", "max"), provider.thinkingCapabilities("glm-5.4").effortValues());
        assertThrows(IllegalArgumentException.class, () -> provider
                .options("glm-5.4", ThinkingConfig.disabled()));
        assertThrows(IllegalArgumentException.class, () -> provider
                .options("glm-5.4", ThinkingConfig.enabledEffort("medium")));
    }

    /**
     * GPT-6.2 Astra/Sol（2026-11-17 发布，官方模型页核实）：reasoning.effort 五档 low..max、
     * 不支持 none（同 6-astra/6.1-sol 口径）；GPT-6.1 Terra（2026-10-29 发布）：六档含 none
     * 可关闭（$1/$5，比 6.1-sol 便宜 50%）。三者均必须已入内置清单。
     */
    @Test
    void openAiGpt62AndTerraEffortTiers_andAreListed() {
        OpenAiProvider provider = new OpenAiProvider("k");
        for (String id : List.of("gpt-6.2-astra", "gpt-6.2-sol")) {
            assertFalse(provider.thinkingCapabilities(id).supportsDisable(), id + " 不支持 none");
            assertEquals(List.of("low", "medium", "high", "xhigh", "max"),
                    provider.thinkingCapabilities(id).effortValues());
            assertTrue(provider.models().stream().anyMatch(m -> m.id().equals(id)),
                    id + " 必须在内置清单");
        }
        assertTrue(provider.thinkingCapabilities("gpt-6.1-terra").supportsDisable(),
                "terra 支持 none 档（官方六档 none..max）");
        assertEquals(List.of("none", "low", "medium", "high", "xhigh", "max"),
                provider.thinkingCapabilities("gpt-6.1-terra").effortValues());
        assertTrue(provider.models().stream().anyMatch(m -> m.id().equals("gpt-6.1-terra")),
                "gpt-6.1-terra 必须在内置清单");
    }

    /**
     * GPT-6.3 Astra（2026-12-11 发布，官方模型页核实）：reasoning.effort 五档 low..max、无 none
     * （同 6.2-astra 口径）；必须已入内置清单且默认仍是 gpt-6.2-sol。
     */
    @Test
    void openAiGpt63AstraEffortTiers_andIsListedWithoutBecomingDefault() {
        OpenAiProvider provider = new OpenAiProvider("k");
        assertFalse(provider.thinkingCapabilities("gpt-6.3-astra").supportsDisable(), "6.3-astra 不支持 none");
        assertEquals(List.of("low", "medium", "high", "xhigh", "max"),
                provider.thinkingCapabilities("gpt-6.3-astra").effortValues());
        assertEquals("max", ((OpenAiChatOptions) provider
                .options("gpt-6.3-astra", ThinkingConfig.enabledEffort("max"))).getReasoningEffort());
        assertThrows(IllegalArgumentException.class,
                () -> provider.options("gpt-6.3-astra", ThinkingConfig.enabledEffort("none")));
        assertTrue(provider.models().stream().anyMatch(m -> m.id().equals("gpt-6.3-astra")),
                "gpt-6.3-astra 必须在内置清单");
        assertEquals("gpt-6.2-sol", provider.defaultModel(), "默认仍是官方 go-to 的 gpt-6.2-sol");
    }

    @Test
    void anthropicUsesAdaptiveAndFableCannotDisable() {
        AnthropicProvider provider = new AnthropicProvider("k");
        AnthropicChatOptions enabled = (AnthropicChatOptions) provider
                .options("claude-opus-5", ThinkingConfig.enabledEffort("high"));
        assertTrue(enabled.getThinking().isAdaptive());
        assertEquals("high", enabled.getOutputConfig().effort().orElseThrow().asString());
        assertThrows(IllegalArgumentException.class,
                () -> provider.options("claude-fable-5", ThinkingConfig.disabled()));
        assertFalse(provider.thinkingCapabilities("claude-fable-5").supportsDisable());
    }

    /** fable 系（含新旗舰 claude-fable-5-1，2026-08 发布）thinking always-on 不可禁用；effort 档位同 opus。 */
    @Test
    void anthropicFable5FamilyCannotDisableThinking() {
        AnthropicProvider provider = new AnthropicProvider("k");
        assertFalse(provider.thinkingCapabilities("claude-fable-5-1").supportsDisable());
        assertThrows(IllegalArgumentException.class,
                () -> provider.options("claude-fable-5-1", ThinkingConfig.disabled()));
        assertEquals(List.of("low", "medium", "high", "max"),
                provider.thinkingCapabilities("claude-fable-5-1").effortValues());
    }

    /**
     * Claude 新旗舰 fable-5-2（2026-11-09）与 haiku-5-5（2026-10-07）：均 thinking always-on
     * 不可禁用（fable 全系如此；haiku-5-5 按 5.5 世代一致性判定——opus-5-5/sonnet-5-5 的 disabled
     * 全档 400 在先），effort 档位同既有口径 low/medium/high/max；且必须已入内置清单。
     */
    @Test
    void anthropicFable52AndHaiku55CannotDisableThinking_andAreListed() {
        AnthropicProvider provider = new AnthropicProvider("k");
        for (String id : List.of("claude-fable-5-2", "claude-haiku-5-5")) {
            assertFalse(provider.thinkingCapabilities(id).supportsDisable(), id + " 应为 thinking always-on");
            assertThrows(IllegalArgumentException.class,
                    () -> provider.options(id, ThinkingConfig.disabled()));
            assertEquals(List.of("low", "medium", "high", "max"),
                    provider.thinkingCapabilities(id).effortValues());
            assertTrue(provider.models().stream().anyMatch(m -> m.id().equals(id)),
                    id + " 必须在内置清单（漏配会选不到）");
        }
    }

    /**
     * claude 5.5（2026-09 下旬发布，官方 thinking 支持表核实）thinking always-on：
     * opus-5-5 标 Always on、sonnet-5-5 的 disabled 全档 400——均不可禁用；effort 档位同 opus。
     * 上代 opus-5 / sonnet-5 接受 disabled，新模型接入不得把它们误伤成不可关闭。
     */
    @Test
    void anthropicClaude55FamilyCannotDisableThinking() {
        AnthropicProvider provider = new AnthropicProvider("k");
        assertFalse(provider.thinkingCapabilities("claude-opus-5-5").supportsDisable());
        assertThrows(IllegalArgumentException.class,
                () -> provider.options("claude-opus-5-5", ThinkingConfig.disabled()));
        assertFalse(provider.thinkingCapabilities("claude-sonnet-5-5").supportsDisable());
        assertThrows(IllegalArgumentException.class,
                () -> provider.options("claude-sonnet-5-5", ThinkingConfig.disabled()));
        assertEquals(List.of("low", "medium", "high", "max"),
                provider.thinkingCapabilities("claude-opus-5-5").effortValues());
        assertEquals(List.of("low", "medium", "high", "max"),
                provider.thinkingCapabilities("claude-sonnet-5-5").effortValues());

        // 上代仍可关闭（官方表：Opus 5 与 Sonnet 5 接受 disabled）
        assertTrue(provider.thinkingCapabilities("claude-opus-5").supportsDisable());
        assertTrue(provider.thinkingCapabilities("claude-sonnet-5").supportsDisable());
    }

    @Test
    void customModelsUseProviderFallbackCapabilities() {
        assertTrue(new OpenAiProvider("k", null, "private-gpt").thinkingCapabilities("private-gpt").configurable());
        assertTrue(new QwenProvider("k", null, "private-qwen").thinkingCapabilities("private-qwen").configurable());
        assertTrue(new ZhipuProvider("k", null, "private-glm").thinkingCapabilities("private-glm").configurable());
        assertTrue(new AnthropicProvider("k", null, "private-claude").thinkingCapabilities("private-claude").configurable());
    }

    /**
     * Gemini 3/4 思考恒开（官方思考指南：没有 off 档，minimal 只是「近关」）→ supportsDisable 恒 false。
     * 档位取官方表的原生名：helium / 3.5-flash-lite 多一档 minimal，其余与未知模型保守给 low/medium/high。
     */
    @Test
    void gemini_thinkingCapabilities_perModelEffortAndNeverDisable() {
        GeminiProvider provider = new GeminiProvider("k");
        assertEquals(List.of("low", "medium", "high"), provider.thinkingCapabilities("gemini-3.8-flash").effortValues());
        assertEquals(List.of("low", "medium", "high"), provider.thinkingCapabilities("gemini-4-carbon").effortValues());
        assertEquals(List.of("low", "medium", "high"), provider.thinkingCapabilities("gemini-4-neon").effortValues());
        assertEquals(List.of("minimal", "low", "medium", "high"), provider.thinkingCapabilities("gemini-helium").effortValues());
        assertEquals(List.of("minimal", "low", "medium", "high"), provider.thinkingCapabilities("gemini-3.5-flash-lite").effortValues());
        assertEquals(List.of("low", "medium", "high"),
                new GeminiProvider("k", null, "my-gemini").thinkingCapabilities("my-gemini").effortValues());
        for (String id : List.of("gemini-3.8-flash", "gemini-helium", "my-gemini")) {
            assertTrue(provider.thinkingCapabilities(id).configurable(), id);
            assertFalse(provider.thinkingCapabilities(id).supportsDisable(), id + "：Gemini 3/4 思考恒开，minimal 不是关");
        }
    }

    @Test
    void gemini_optionsThinking_defaultLeavesLevelNullAndEffortMapsToLevel() {
        GeminiProvider provider = new GeminiProvider("k");
        assertNull(((GoogleGenAiChatOptions) provider.options("gemini-3.8-flash", ThinkingConfig.defaults())).getThinkingLevel(),
                "DEFAULT 不设 thinkingLevel，走模型默认档");
        assertEquals(GoogleGenAiThinkingLevel.HIGH,
                ((GoogleGenAiChatOptions) provider.options("gemini-3.8-flash", ThinkingConfig.enabledEffort("high"))).getThinkingLevel());
        assertEquals(GoogleGenAiThinkingLevel.MINIMAL,
                ((GoogleGenAiChatOptions) provider.options("gemini-3.5-flash-lite", ThinkingConfig.enabledEffort("minimal"))).getThinkingLevel());
        assertEquals("gemini-3.8-flash",
                ((GoogleGenAiChatOptions) provider.options("gemini-3.8-flash", ThinkingConfig.enabledEffort("high"))).getModel(),
                "带思考配置的 options 同样必须显式带 model");
        assertThrows(IllegalArgumentException.class, () -> provider.options("gemini-3.8-flash", ThinkingConfig.disabled()));
        assertThrows(IllegalArgumentException.class, () -> provider.options("gemini-3.8-flash", ThinkingConfig.enabledEffort("minimal")),
                "3.8-flash 对 minimal 直接报错（官方模型页）");
        // xhigh：Gemini 4 官方支持，但 Spring AI 2.1.1 的 GoogleGenAiThinkingLevel 没有该值 → 不暴露
        assertThrows(IllegalArgumentException.class, () -> provider.options("gemini-4-neon", ThinkingConfig.enabledEffort("xhigh")));
    }
}
