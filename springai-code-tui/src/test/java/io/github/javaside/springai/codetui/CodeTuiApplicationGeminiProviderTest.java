package io.github.javaside.springai.codetui;

import io.github.javaside.springai.codetui.agent.llm.LlmProvider;
import io.github.javaside.springai.codetui.agent.llm.ProviderRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Gemini 在装配层的接线：仅配 {@code GEMINI_API_KEY} 时注册表激活 gemini（默认模型 gemini-3.8-flash）；
 * 注册表顺序是「无偏好时的回退序」，直连 provider 排在聚合网关之前。
 */
class CodeTuiApplicationGeminiProviderTest {

    @Test
    void geminiKeyOnly_activatesGeminiWithDefaultModel(@TempDir Path root) {
        ProviderRegistry registry = CodeTuiApplication.createProviderRegistry(root,
                Map.of("GEMINI_API_KEY", "k"));
        assertEquals("gemini", registry.active().id());
        assertEquals("gemini-3.8-flash", registry.activeModelId());
        assertEquals(5L, registry.allModels().stream().filter(m -> m.providerId().equals("gemini")).count(),
                "内置清单五个模型全部进入 /model 列表");
    }

    @Test
    void geminiProxyAndBaseUrl_arePassedThroughToProvider(@TempDir Path root) {
        ProviderRegistry registry = CodeTuiApplication.createProviderRegistry(root,
                Map.of("GEMINI_API_KEY", "k", "GEMINI_BASE_URL", "http://127.0.0.1:1", "GEMINI_MODELS", "my-gemini",
                        "GEMINI_PROXY", "http://127.0.0.1:7890"));
        assertEquals("my-gemini", registry.activeModelId(), "GEMINI_MODELS 首项即默认模型");
        assertTrue(registry.active().chatModel() != null, "带 baseUrl/代理也能装配（不发请求）");
    }

    @Test
    void providerOrder_putsGeminiAfterOpenAiBeforeGateway(@TempDir Path root) {
        ProviderRegistry registry = CodeTuiApplication.createProviderRegistry(root,
                Map.of("DEEPSEEK_API_KEY", "k"));
        assertEquals(List.of("deepseek", "zhipu", "qwen", "anthropic", "openai", "gemini", "opencode-go"),
                registry.allProviders().stream().map(LlmProvider::id).toList());
        assertEquals("deepseek", registry.active().id(), "无偏好时仍按列表序取第一个可用的");
    }
}
