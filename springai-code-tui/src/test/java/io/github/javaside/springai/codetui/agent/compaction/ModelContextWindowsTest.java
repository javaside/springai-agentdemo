package io.github.javaside.springai.codetui.agent.compaction;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 智谱视觉模型的内置窗口（2026-09-01 官方文档核实）：flash 1M / 4.6v 128K / 4.5v 64K。 */
class ModelContextWindowsTest {

    private final ModelContextWindows windows =
            ModelContextWindows.parse(null, ModelContextWindows.DEFAULT_UNKNOWN_WINDOW);

    @Test
    void zhipuVisionWindowsAreBuiltIn() {
        assertEquals(1_000_000L, windows.resolve("zhipu", "glm-5.3-flash"));
        assertEquals(128_000L, windows.resolve("zhipu", "glm-4.6v"));
        assertEquals(64_000L, windows.resolve("zhipu", "glm-4.5v"));
    }

    @Test
    void unverifiedZhipuVisionModelsFallBackConservatively() {
        // glm-4v / glm-4.1v 窗口未核实 → 不进表，落保守兜底 128k（可用 CODETUI_CONTEXT_WINDOWS 覆盖）。
        assertEquals(ModelContextWindows.DEFAULT_UNKNOWN_WINDOW, windows.resolve("zhipu", "glm-4v-plus"));
        assertEquals(ModelContextWindows.DEFAULT_UNKNOWN_WINDOW, windows.resolve("zhipu", "glm-4.1v-thinking"));
    }

    @Test
    void textFlagshipEntryUnaffected() {
        assertEquals(1_000_000L, windows.resolve("zhipu", "glm-5.3"), "既有条目不因新增而漂移");
    }

    /** glm-5.4（2026-11-23 上线，官方切换指南核实）：1M 上下文，防落 128K 保守兜底。 */
    @Test
    void glm54WindowIsBuiltIn() {
        assertEquals(1_000_000L, windows.resolve("zhipu", "glm-5.4"));
    }

    /** Anthropic 2026-09 在售窗口（官方模型总览核实）：fable-5-1 / opus-5 / sonnet-5 均 1M。 */
    @Test
    void anthropicCurrentModelsWindowsAreBuiltIn() {
        assertEquals(1_000_000L, windows.resolve("anthropic", "claude-fable-5-1"));
        assertEquals(1_000_000L, windows.resolve("anthropic", "claude-opus-5"));
        assertEquals(1_000_000L, windows.resolve("anthropic", "claude-sonnet-5"));
    }

    /** claude 5.5（2026-09 下旬发布，官方模型总览核实）：opus-5-5 / sonnet-5-5 均 1M 上下文。 */
    @Test
    void anthropicClaude55WindowsAreBuiltIn() {
        assertEquals(1_000_000L, windows.resolve("anthropic", "claude-opus-5-5"));
        assertEquals(1_000_000L, windows.resolve("anthropic", "claude-sonnet-5-5"));
    }

    /** GPT-6.2 Astra/Sol（2026-11-17）与 GPT-6.1 Terra（2026-10-29），官方模型页核实：均 1.05M / 128K。 */
    @Test
    void openAiGpt62AndTerraWindowsAreBuiltIn() {
        assertEquals(1_050_000L, windows.resolve("openai", "gpt-6.2-astra"));
        assertEquals(1_050_000L, windows.resolve("openai", "gpt-6.2-sol"));
        assertEquals(1_050_000L, windows.resolve("openai", "gpt-6.1-terra"));
    }

    /** gpt-6.3-astra（2026-12-11 发布，官方模型页：1,050,000 上下文 / 128,000 输出）。 */
    @Test
    void openAiGpt63AstraWindowIsBuiltIn() {
        assertEquals(1_050_000L, windows.resolve("openai", "gpt-6.3-astra"));
    }

    /** Claude 5.2 / Haiku 5.5（2026-11-09 / 2026-10-07 发布，官方与 ampcode 模型页核实）：均 1M 上下文。 */
    @Test
    void anthropicFable52AndHaiku55WindowsAreBuiltIn() {
        assertEquals(1_000_000L, windows.resolve("anthropic", "claude-fable-5-2"));
        assertEquals(1_000_000L, windows.resolve("anthropic", "claude-haiku-5-5"));
    }

    /** gpt-6-astra（2026-09-03 发布，OpenAI 官方模型页核实）：上下文 1,050,000 token。 */
    @Test
    void gpt6AstraWindowIsBuiltIn() {
        assertEquals(1_050_000L, windows.resolve("openai", "gpt-6-astra"));
        assertEquals(1_050_000L, windows.resolve("zhipu", "gpt-6-astra"),
                "同名模型回退：兼容层转发同 id 时应取原厂窗口而非保守兜底");
    }

    /** gpt-6.1-sol / gpt-6-luna（官方模型页，2026-10-22 核实）：均为 1,050,000，漏登记会落 128K 保守兜底。 */
    @Test
    void gpt61SolAndGpt6LunaWindowsAreBuiltIn() {
        assertEquals(1_050_000L, windows.resolve("openai", "gpt-6.1-sol"));
        assertEquals(1_050_000L, windows.resolve("openai", "gpt-6-luna"));
    }

    /** Gemini（官方模型页 2026-12-22 核实）：五个内置模型均 1,048,576；未核实的 3.6-flash 落保守兜底而不是猜。 */
    @Test
    void geminiWindowsAreBuiltIn() {
        for (String id : new String[]{"gemini-3.8-flash", "gemini-4-carbon", "gemini-4-neon", "gemini-helium",
                "gemini-3.5-flash-lite"}) {
            assertEquals(1_048_576L, windows.resolve("gemini", id), id);
        }
        assertEquals(128_000L, windows.resolve("gemini", "gemini-3.6-flash"), "未核实的模型落 128K 保守兜底");
    }
}
