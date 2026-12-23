package io.github.javaside.springai.codetui.agent.media;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VisionModelsTest {

    @Test
    void knownVisionModelsAreSupported() {
        assertTrue(VisionModels.supportsImage("gpt-5.6-sol"), "gpt-5.6-sol");
        assertTrue(VisionModels.supportsImage("gpt-6-astra"), "gpt-6-astra（2026-09-03 发布，文本+图像输入）");
        assertTrue(VisionModels.supportsImage("claude-opus-5"), "claude-opus-5");
        assertTrue(VisionModels.supportsImage("qwen-vl-max"), "qwen-vl-max");
        assertTrue(VisionModels.supportsImage("glm-4v-plus"), "glm-4v-plus");
    }

    /** 边界：gpt-6-astra 支持视觉不代表 gpt-6 家族未发布成员也支持；astra 系快照/fast id 是同一模型，前缀放行。 */
    @Test
    void gpt6FamilyBoundary() {
        // 家族其他成员未经核实 → 不支持
        assertFalse(VisionModels.supportsImage("gpt-6"), "裸 gpt-6");
        assertFalse(VisionModels.supportsImage("gpt-6-mini"), "gpt-6-mini（未发布未核实）");
        assertFalse(VisionModels.supportsImage("gpt-6-turbo"), "gpt-6-turbo（未发布未核实）");
        // OpenAI 有 dated snapshot 惯例（gpt-4o-2024-05-13）：astra 快照/fast id 同为 Astra 模型，应放行
        assertTrue(VisionModels.supportsImage("gpt-6-astra-2026-09-03"), "astra dated 快照 id");
        assertTrue(VisionModels.supportsImage("gpt-6-astra-fast"), "astra fast 模式 id（若存在）");
    }

    /** gpt-6.1-sol / gpt-6-luna（官方模型页 2026-10-22 核实：文本+图像输入）；dated 快照同模型放行。 */
    @Test
    void gpt61SolAndGpt6LunaSupportImage() {
        assertTrue(VisionModels.supportsImage("gpt-6.1-sol"), "gpt-6.1-sol（2026-10-19 上线）");
        assertTrue(VisionModels.supportsImage("gpt-6-luna"), "gpt-6-luna（2026-09-22 上线）");
        assertTrue(VisionModels.supportsImage("gpt-6.1-sol-2026-10-19"), "6.1-sol dated 快照 id");
        assertTrue(VisionModels.supportsImage("gpt-6-luna-fast"), "luna fast 模式 id（若存在）");
        // 已核实三成员之外仍是未知：被取代的 gpt-6-sol 没接入、没核实视觉，不进名单
        assertFalse(VisionModels.supportsImage("gpt-6-sol"), "gpt-6-sol（被 6.1 取代，未接入未核实）");
    }

    /** gpt-6.3-astra（2026-12-11 发布，官方模型页：文本+图像输入）；dated 快照同模型放行。 */
    @Test
    void gpt63AstraSupportsImage() {
        assertTrue(VisionModels.supportsImage("gpt-6.3-astra"), "gpt-6.3-astra");
        assertTrue(VisionModels.supportsImage("gpt-6.3-astra-2026-12-11"), "6.3-astra dated 快照 id");
        assertFalse(VisionModels.supportsImage("gpt-6.3"), "裸 gpt-6.3 未经核实不进名单");
    }

    @Test
    void textOnlyModelsAreNotSupported() {
        assertFalse(VisionModels.supportsImage("deepseek-chat"), "deepseek-chat");
        assertFalse(VisionModels.supportsImage("deepseek-reasoner"), "deepseek-reasoner");
    }

    /** 关键：自定义 / 兼容层转发的未知 id 一律当作不支持——判错方向必须安全。 */
    @Test
    void unknownModelDefaultsToUnsupported() {
        assertFalse(VisionModels.supportsImage("my-private-model"), "自定义 id");
        assertFalse(VisionModels.supportsImage(""), "空串");
        assertFalse(VisionModels.supportsImage(null), "null");
    }

    @Test
    void matchingIsCaseInsensitive() {
        assertTrue(VisionModels.supportsImage("GPT-5.6-Sol"), "大小写混写的已知 id");
    }

    /** kill switch 的语义：只有明确的 off（忽略大小写与空白）关闭，其余一律开启。 */
    @Test
    void killSwitchRecognisesOnlyExplicitOff() {
        assertFalse(VisionModels.enabledFor("off"), "off 应关闭");
        assertFalse(VisionModels.enabledFor("  OFF  "), "大小写与空白应忽略");
        assertTrue(VisionModels.enabledFor(null), "未配置 = 开启");
        assertTrue(VisionModels.enabledFor(""), "空串 = 开启");
        assertTrue(VisionModels.enabledFor("on"));
        assertTrue(VisionModels.enabledFor("false"), "刻意不认 false/0/no——只认 off，少一种猜法");
    }

    /** 智谱视觉线 2025-12 起的新前缀（glm-4.6v / glm-5.3-flash / glm-5.4 / glm-5v）。 */
    @Test
    void zhipuNewVisionLineIsSupported() {
        assertTrue(VisionModels.supportsImage("glm-4.6v"), "glm-4.6v");
        assertTrue(VisionModels.supportsImage("glm-4.6v-flash"), "glm-4.6v-flash（免费档）");
        assertTrue(VisionModels.supportsImage("glm-5.3-flash"), "glm-5.3-flash（GLM-5 首个原生多模态）");
        assertTrue(VisionModels.supportsImage("glm-5.4"), "glm-5.4（2026-11-23 上线，视觉+泛编码旗舰）");
        assertTrue(VisionModels.supportsImage("glm-5v-turbo"), "glm-5v 系（GLM-5V-Turbo，确切 id 未核实但前缀安全）");
    }

    /** 关键防误伤：glm-5.3-flash 是视觉模型不代表 glm-5.3 是——前缀必须整体匹配到 flash。 */
    @Test
    void zhipuTextFlagshipsAreNotSupported() {
        assertFalse(VisionModels.supportsImage("glm-5.3"), "glm-5.3 纯文本旗舰");
        assertFalse(VisionModels.supportsImage("glm-5.2"), "glm-5.2");
        assertFalse(VisionModels.supportsImage("glm-5.1"), "glm-5.1");
        assertFalse(VisionModels.supportsImage("glm-5-turbo"), "glm-5-turbo");
        assertFalse(VisionModels.supportsImage("glm-5"), "裸 glm-5 不是 glm-5v");
    }

    /**
     * Gemini 聊天模型都是多模态输入（官方模型页：Gemini 4 系 Text/Image/Audio/Video/文档；
     * 3.8-flash 文本/图像/视频/音频/PDF）。名单按<b>精确 id</b>——不用宽前缀 {@code gemini-}：
     * embedding（gemini-embedding-2）、TTS、Live 都共用这个前缀，宽前缀会把它们误判成视觉模型。
     */
    @Test
    void geminiChatModelsSupportImageButNonChatIdsDoNot() {
        for (String id : java.util.List.of("gemini-3.8-flash", "gemini-4-carbon", "gemini-4-neon", "gemini-helium",
                "gemini-3.5-flash-lite")) {
            assertTrue(VisionModels.supportsImage(id), id + " 应支持视觉（官方模型页 2026-12-22 核实）");
        }
        assertFalse(VisionModels.supportsImage("gemini-embedding-2"), "名单按精确 id，不按宽前缀 gemini-");
        assertFalse(VisionModels.supportsImage("gemini-3.6-flash"), "未核实的模型不进名单（GEMINI_MODELS 可配，但视觉判不支持）");
        assertFalse(VisionModels.supportsImage("gemini-"), "裸前缀本身不是模型");
    }
}
