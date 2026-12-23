package io.github.javaside.springai.codetui.agent.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 各 Provider 的 *_MODELS 环境变量接入：配置来的清单生效且首项为默认；不配置回退内置清单。 */
class ProviderModelsEnvTest {

    @Test
    void deepseek_modelsEnv_overridesList_firstIsDefault() {
        DeepSeekProvider p = new DeepSeekProvider("key", null, "m-a, m-b");
        assertEquals(java.util.List.of("m-a", "m-b"),
                p.models().stream().map(ModelOption::id).toList());
        assertEquals("m-a", p.defaultModel());
    }

    @Test
    void deepseek_noEnv_builtInList_defaultIsFirst() {
        DeepSeekProvider p = new DeepSeekProvider("key", null, null);
        assertEquals("deepseek-v4-pro", p.defaultModel());
        assertEquals("deepseek-v4-pro", p.models().get(0).id());   // 内置清单首项 = 默认（本 Task 调序）
        assertEquals(2, p.models().size());   // pro + flash（2026-09-21 改名：flash 与 flash-vision 已合并）
    }

    @Test
    void zhipu_modelsEnv_overridesList_firstIsDefault() {
        ZhipuProvider p = new ZhipuProvider("key", null, "glm-x, glm-y");
        assertEquals("glm-x", p.defaultModel());
        assertEquals(2, p.models().size());
    }

    @Test
    void zhipu_noEnv_builtInDefault() {
        // 2026-11-23 起默认旗舰 glm-5.4（视觉+泛编码；仅 coding 端点可用，见 ZhipuProvider 注释）
        assertEquals("glm-5.4", new ZhipuProvider("key", null, null).defaultModel());
    }

    @Test
    void qwen_modelsEnv_overridesList_firstIsDefault() {
        QwenProvider p = new QwenProvider("key", null, "qwen-x");
        assertEquals("qwen-x", p.defaultModel());
        assertEquals(1, p.models().size());
    }

    @Test
    void qwen_noEnv_builtInDefault() {
        assertEquals("qwen3.7-max", new QwenProvider("key", null, null).defaultModel());
    }

    @Test
    void anthropic_modelsEnv_overridesList_firstIsDefault() {
        AnthropicProvider p = new AnthropicProvider("key", null, "claude-x, claude-y");
        assertEquals("claude-x", p.defaultModel());
    }

    @Test
    void anthropic_noEnv_builtInDefault() {
        AnthropicProvider p = new AnthropicProvider("key", null, null);
        assertEquals("claude-opus-5-5", p.defaultModel());
        // 2026-11 在售：opus-5-5 / sonnet-5-5 / fable-5-2（2026-11-09）/ haiku-5-5（2026-10-07）；
        // fable-5-1 / haiku-4-5 与上代 opus-5 / sonnet-5 / fable-5、opus-4-8 保留为 legacy。
        assertEquals(10, p.models().size());
        assertTrue(p.models().stream().anyMatch(m -> m.id().equals("claude-sonnet-5-5")),
                "新均衡档 claude-sonnet-5-5 应出现在内置清单");
        assertTrue(p.models().stream().anyMatch(m -> m.id().equals("claude-fable-5-2")),
                "新旗舰 claude-fable-5-2 应出现在内置清单");
        assertTrue(p.models().stream().anyMatch(m -> m.id().equals("claude-haiku-5-5")),
                "快档 claude-haiku-5-5 应出现在内置清单");
        assertTrue(p.models().stream().anyMatch(m -> m.id().equals("claude-fable-5-1")),
                "上代旗舰 claude-fable-5-1 应保留在清单");
        assertTrue(p.models().stream().anyMatch(m -> m.id().equals("claude-fable-5")),
                "上代旗舰 claude-fable-5 应保留在清单末尾");
    }

    @Test
    void openai_modelsEnv_overridesList_firstIsDefault() {
        OpenAiProvider p = new OpenAiProvider("key", null, "gpt-x");
        assertEquals("gpt-x", p.defaultModel());
    }

    @Test
    void openai_noEnv_builtInDefault() {
        // 2026-11-17 GPT-6.2 发布后默认切 gpt-6.2-sol（官方 go-to 定位）；2026-12-11 GPT-6.3 Astra 入列后
        // 清单 12 项（6.3-astra + 6.2×2 + terra，6-astra/5.6 家族/5.5/5.4 保留回退），默认不变。
        OpenAiProvider p = new OpenAiProvider("key", null, null);
        assertEquals("gpt-6.2-sol", p.defaultModel());
        assertEquals(12, p.models().size());
    }

    @Test
    void opencodeGo_modelsEnv_overridesList_firstIsDefault() {
        OpencodeGoProvider p = new OpencodeGoProvider("key", null, "go-x, go-y");
        assertEquals("go-x", p.defaultModel());
        assertEquals(2, p.models().size());
    }

    @Test
    void opencodeGo_noEnv_builtInDefault() {
        OpencodeGoProvider provider = new OpencodeGoProvider("key", null, null);
        assertEquals("deepseek-v4-pro", provider.defaultModel());
        assertTrue(provider.models().stream()
                .anyMatch(model -> model.id().equals("deepseek-flash")),
                "OpenCode Go 官方视觉模型应出现在内置清单");
    }

    @Test
    void opencodeGo_onlyOfficialVisionModel_acceptsImages() {
        OpencodeGoProvider provider = new OpencodeGoProvider("key");

        assertTrue(provider.capabilities("deepseek-flash").supportsImageInput());
        assertFalse(provider.capabilities("deepseek-v4-pro").supportsImageInput());
        assertFalse(provider.capabilities("gpt-5.6-luna").supportsImageInput(),
                "Go 网关未声明支持视觉的模型不能沿用全局前缀名单");
        assertFalse(provider.capabilities("custom-vision-model").supportsImageInput());
    }
}
