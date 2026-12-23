package io.github.javaside.springai.codetui.agent.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProviderCapabilitiesTest {

    @Test
    void openAiVisionModelsReportImageSupport() {
        LlmProvider p = new OpenAiProvider("sk-fake");
        assertTrue(p.capabilities("gpt-5.6-sol").supportsImageInput(), "gpt-5.6-sol 应支持视觉");
        assertTrue(p.capabilities("gpt-6-astra").supportsImageInput(), "gpt-6-astra 应支持视觉（2026-09-03 发布）");
        // GPT-6 家族三个已核实成员均文本+图像输入（官方模型页，2026-10-22 核实）
        assertTrue(p.capabilities("gpt-6.1-sol").supportsImageInput(), "gpt-6.1-sol 应支持视觉（2026-10-19 上线）");
        assertTrue(p.capabilities("gpt-6-luna").supportsImageInput(), "gpt-6-luna 应支持视觉（2026-09-22 上线）");
        assertTrue(p.capabilities("gpt-6.3-astra").supportsImageInput(), "gpt-6.3-astra 应支持视觉（2026-12-11 发布）");
    }

    @Test
    void deepSeekReportsNoImageSupport() {
        LlmProvider p = new DeepSeekProvider("sk-fake");
        assertFalse(p.capabilities("deepseek-chat").supportsImageInput(), "DeepSeek 无视觉模型");
    }

    /** 自定义模型清单里的未知 id：即使配在 OpenAI 家，也判不支持——判错方向必须安全。 */
    @Test
    void unknownCustomModelIsNotVisionCapable() {
        LlmProvider p = new OpenAiProvider("sk-fake", null, "my-private-model");
        assertFalse(p.capabilities("my-private-model").supportsImageInput(),
                "未知 id 必须判不支持，否则会真发出去吃 400");
    }

    /** 视频本期一律不支持——字段保留但恒 false。 */
    @Test
    void videoIsNeverSupportedThisPhase() {
        assertFalse(new OpenAiProvider("sk-fake").capabilities("gpt-5.6-sol").supportsVideoInput(),
                "本期不投递视频");
    }

    /** Gemini：内置模型多模态输入；名单外的 id（含同前缀的 embedding）一律判不支持——判错方向必须安全。 */
    @Test
    void geminiReportsImageSupportForKnownModelsOnly() {
        LlmProvider p = new GeminiProvider("k");
        assertTrue(p.capabilities("gemini-3.8-flash").supportsImageInput(), "gemini-3.8-flash 应支持视觉");
        assertTrue(p.capabilities("gemini-4-carbon").supportsImageInput(), "gemini-4-carbon 应支持视觉");
        assertFalse(p.capabilities("gemini-embedding-2").supportsImageInput(), "同前缀的嵌入模型不是视觉模型");
        assertFalse(p.capabilities("gemini-3.8-flash").supportsVideoInput(), "本期不投递视频，即便模型本身支持");
    }
}
