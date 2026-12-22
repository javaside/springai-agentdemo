package io.github.javaside.springai.codetui.agent.llm;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.annotation.Tool;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Gemini 真机冒烟（手动/验收用）：打真实 Gemini 端点，走「流式 + 工具调用」，并验证
 * <b>thought signature 回放</b>——Gemini 3/4 在 functionCall 上带签名，下一轮必须原样带回
 * （Spring AI 模块把它存在 part 的 payload 里；丢了会破坏多轮推理连续性）。
 *
 * <p>默认跳过；双门控：{@code CODETUI_LIVE_TESTS=1} 且配了 {@code GEMINI_API_KEY} 才跑
 * （会产生真实调用；gemini-3.8-flash 有免费档）。国内直连不通时另配 {@code GEMINI_PROXY}，或把
 * {@code GEMINI_BASE_URL} 指到中转：
 * <pre>
 *   CODETUI_LIVE_TESTS=1 mvn -pl springai-code-tui -am test \
 *       -Dtest='GeminiRealStreamingToolCallSmokeTest' -Dsurefire.failIfNoSpecifiedTests=false
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "CODETUI_LIVE_TESTS", matches = "1")   // 默认不跑：联网、花钱、墙钟断言天生不稳
@EnabledIfEnvironmentVariable(named = "GEMINI_API_KEY", matches = ".+")
class GeminiRealStreamingToolCallSmokeTest {

    static class WeatherTool {
        final AtomicBoolean invoked = new AtomicBoolean();

        @Tool(description = "查询指定城市的当前天气")
        String getWeather(String city) {
            invoked.set(true);
            return city + "：晴，25℃";
        }
    }

    private static GeminiProvider provider() {
        return new GeminiProvider(System.getenv("GEMINI_API_KEY"), System.getenv("GEMINI_BASE_URL"),
                System.getenv("GEMINI_MODELS"), System.getenv("GEMINI_PROXY"));
    }

    @Test
    void streamingToolCall_completesAndSignatureReplaysNextTurn() {
        GeminiProvider p = provider();
        WeatherTool tool = new WeatherTool();
        ChatClient client = ChatClient.builder(p.chatModel()).defaultTools(tool).build();

        List<ChatResponse> chunks = client.prompt()
                .user("调用工具查询北京天气，并告诉我结果")
                .options(p.options(p.defaultModel()).mutate())
                .stream().chatResponse()
                .collectList()
                .block(Duration.ofMinutes(3));

        assertTrue(tool.invoked.get(), "模型应触发工具调用（流式 functionCall 分片路径）");
        assertNotNull(chunks);
        String text = joinText(chunks);
        assertFalse(text.isBlank(), "工具结果回填后应有非空流式回答，实际：" + text);

        // ── 另起一段直接走 ChatModel（不经 ChatClient 的 ToolCallingAdvisor——它在内部消化工具调用那一段，
        //    流到客户端的 chunk 里没有 functionCall）：拿到带 functionCall 的 assistant 消息，连同 part 上的
        //    thoughtSignature payload 与 tool result 拼回历史再发一次——签名/id 回放若被服务端拒绝（400），
        //    这里会以 RuntimeException 抛出。
        org.springframework.ai.google.genai.GoogleGenAiChatOptions raw = org.springframework.ai.google.genai.GoogleGenAiChatOptions
                .builder().model(p.defaultModel()).toolCallbacks(org.springframework.ai.support.ToolCallbacks.from(tool)).build();
        List<ChatResponse> rawChunks = p.chatModel().stream(new Prompt(List.of(new UserMessage("调用工具查询上海天气")), raw))
                .collectList().block(Duration.ofMinutes(3));
        assertNotNull(rawChunks);
        AssistantMessage callMessage = rawChunks.stream()
                .flatMap(c -> c.getResults().stream())
                .map(g -> (AssistantMessage) g.getOutput())
                .filter(AssistantMessage::hasToolCalls)
                .findFirst()
                .orElseThrow(() -> new AssertionError("直连流式响应里没找到带工具调用的 assistant 消息，parts："
                        + rawChunks.stream().flatMap(c -> c.getResults().stream()).map(g -> g.getOutput().getParts()).toList()));
        assertTrue(callMessage.getParts().stream().anyMatch(part -> part.payload() != null),
                "Gemini 3/4 的 functionCall 应带 thoughtSignature（part payload 非空）；没有则本用例验证不到回放");
        assertFalse(callMessage.getToolCalls().get(0).id().isEmpty(),
                "该端点应给 functionCall 带 id（否则 GeminiFunctionResponseIdInterceptor 的回放验证不到）");

        List<Message> history = new ArrayList<>();
        history.add(new UserMessage("调用工具查询上海天气"));
        history.add(callMessage);
        history.add(ToolResponseMessage.builder().responses(List.of(new ToolResponseMessage.ToolResponse(
                callMessage.getToolCalls().get(0).id(), callMessage.getToolCalls().get(0).name(), "上海：多云，18℃"))).build());
        history.add(new UserMessage("刚才查到的上海天气怎么样？一句话回答。"));
        ChatResponse second = p.chatModel().call(new Prompt(history, p.options(p.defaultModel())));

        String secondText = second.getResult().getOutput().getText();
        assertNotNull(secondText, "带签名与 id 历史的第二轮应正常返回（回放不被 400 拒绝）");
        assertFalse(secondText.isBlank(), "第二轮应有非空回答");
    }

    /**
     * 会话恢复场景：{@code FileSessionRepository} 只持久化 assistant 的 content + toolCalls，不存 part 上的
     * thoughtSignature payload——{@code -c} 恢复后发给 Gemini 的 functionCall 是「有 id、无签名」。
     * 2026-12-22 实测端点接受这种历史（签名是推理连续性的质量要求，不是硬校验）；这条用例钉住该事实：
     * 哪天 Google 改成硬校验，这里会先红，提醒把签名持久化（模块已支持从 assistant metadata 的
     * {@code thoughtSignatures} 回放）。
     */
    @Test
    void restoredHistoryWithoutSignature_isAcceptedByEndpoint() {
        GeminiProvider p = provider();
        var raw = org.springframework.ai.google.genai.GoogleGenAiChatOptions.builder().model(p.defaultModel())
                .toolCallbacks(org.springframework.ai.support.ToolCallbacks.from(new WeatherTool())).build();
        List<ChatResponse> chunks = p.chatModel().stream(new Prompt(List.of(new UserMessage("调用工具查询深圳天气")), raw))
                .collectList().block(Duration.ofMinutes(3));
        assertNotNull(chunks);
        AssistantMessage call = chunks.stream().flatMap(c -> c.getResults().stream())
                .map(g -> (AssistantMessage) g.getOutput()).filter(AssistantMessage::hasToolCalls)
                .findFirst().orElseThrow();
        // 同 FileSessionRepository.toMessage 的还原方式：只有 content + toolCalls
        AssistantMessage restored = AssistantMessage.builder().content(call.getText()).toolCalls(call.getToolCalls()).build();

        List<Message> history = new ArrayList<>();
        history.add(new UserMessage("调用工具查询深圳天气"));
        history.add(restored);
        history.add(ToolResponseMessage.builder().responses(List.of(new ToolResponseMessage.ToolResponse(
                call.getToolCalls().get(0).id(), call.getToolCalls().get(0).name(), "深圳：晴，30℃"))).build());
        history.add(new UserMessage("刚才查到的深圳天气怎么样？一句话回答。"));
        ChatResponse second = p.chatModel().call(new Prompt(history, p.options(p.defaultModel())));
        String text = second.getResult().getOutput().getText();
        assertNotNull(text, "恢复出的「无签名」历史应被端点接受");
        assertFalse(text.isBlank());
    }

    private static String joinText(List<ChatResponse> chunks) {
        StringBuilder sb = new StringBuilder();
        for (ChatResponse c : chunks) {
            if (c.getResult() != null && c.getResult().getOutput() != null
                    && c.getResult().getOutput().getText() != null) {
                sb.append(c.getResult().getOutput().getText());
            }
        }
        return sb.toString();
    }
}
