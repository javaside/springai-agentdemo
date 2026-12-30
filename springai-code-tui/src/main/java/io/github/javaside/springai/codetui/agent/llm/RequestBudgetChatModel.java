package io.github.javaside.springai.codetui.agent.llm;

import io.github.javaside.springai.codetui.agent.media.ImageProfile;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.MediaContent;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tokenizer.TokenCountEstimator;
import reactor.core.publisher.Flux;

import java.util.HashMap;
import java.util.concurrent.CancellationException;
import java.util.function.ToLongFunction;

/** 仅主链使用：每次工具续轮都要针对已兑现媒体的完整请求重新判断。 */
public final class RequestBudgetChatModel implements ChatModel {
    private final ChatModel delegate;
    private final ToLongFunction<Prompt> inputTokens;
    private final ToLongFunction<Prompt> window;

    private RequestBudgetChatModel(ChatModel delegate, ToLongFunction<Prompt> inputTokens, ToLongFunction<Prompt> window) {
        this.delegate = delegate;
        this.inputTokens = inputTokens;
        this.window = window;
    }

    public static ChatModel wrap(ChatModel delegate, ToLongFunction<Prompt> inputTokens, ToLongFunction<Prompt> window) {
        return new RequestBudgetChatModel(delegate, inputTokens, window);
    }

    public static final class Rejected extends RuntimeException {
        private Rejected(String reason) { super(reason); }
    }

    @Override public ChatOptions getOptions() { return delegate.getOptions(); }
    @SuppressWarnings("removal")
    @Override public ChatOptions getDefaultOptions() { return delegate.getDefaultOptions(); }

    @Override public ChatResponse call(Prompt prompt) {
        check(prompt);
        return delegate.call(prompt);
    }

    @Override public Flux<ChatResponse> stream(Prompt prompt) {
        return Flux.defer(() -> {
            check(prompt);
            return delegate.stream(prompt);
        });
    }

    private void check(Prompt prompt) {
        checkCancelled();
        validatePairs(prompt);
        long capacity = window.applyAsLong(prompt);
        if (capacity <= 0) throw new Rejected("主请求上下文窗口无效，请检查模型配置。");
        Integer max = prompt.getOptions() == null ? null : prompt.getOptions().getMaxTokens();
        long reserve = max != null && max > 0 ? max : Math.min(8192L, 1 + (capacity - 1) / 10);
        long input = inputTokens.applyAsLong(prompt);
        if (input < 0 || input > capacity - reserve) {
            throw new Rejected("主请求超出上下文窗口（估算输入 " + input + "，输出预留 " + reserve
                    + "，窗口 " + capacity + "），请缩短输入或先整理上下文。");
        }
        checkCancelled();
    }

    private static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("主请求已取消");
    }

    private static void validatePairs(Prompt prompt) {
        var pending = new HashMap<String, String>();
        for (var message : prompt.getInstructions()) {
            if (message instanceof ToolResponseMessage tool) {
                if (tool.getResponses().isEmpty()) throw invalidPair();
                for (var result : tool.getResponses()) {
                    if (result.name() == null || !result.name().equals(pending.remove(result.id()))) throw invalidPair();
                }
            } else {
                if (!pending.isEmpty()) throw invalidPair();
                if (message instanceof AssistantMessage assistant) {
                    for (var call : assistant.getToolCalls()) {
                        if (call.id() == null || call.id().isBlank() || call.name() == null || call.name().isBlank()
                                || pending.put(call.id(), call.name()) != null) throw invalidPair();
                    }
                }
            }
        }
        if (!pending.isEmpty()) throw invalidPair();
    }

    private static Rejected invalidPair() {
        return new Rejected("工具调用与返回结果不匹配，请开启新会话。");
    }

    public static long estimate(Prompt prompt, TokenCountEstimator estimator, ImageProfile profile) {
        long total = 0;
        for (var message : prompt.getInstructions()) {
            total = add(total, estimator, message.getText());
            if (message instanceof AssistantMessage assistant) {
                for (var call : assistant.getToolCalls()) {
                    total = add(total, estimator, call.id(), call.type(), call.name(), call.arguments());
                }
            } else if (message instanceof ToolResponseMessage tool) {
                for (var result : tool.getResponses()) {
                    total = add(total, estimator, result.id(), result.name(), result.responseData());
                }
            }
            if (message instanceof MediaContent content) {
                // 只算实际随请求发送的媒体；不读跨轮累计快照。无尺寸信息时按该家的最大边长保守预留。
                for (var ignored : content.getMedia()) {
                    total = plus(total, profile.estimateTokens(profile.maxEdge(), profile.maxEdge()));
                }
            }
        }
        if (prompt.getOptions() instanceof ToolCallingChatOptions tools && tools.getToolCallbacks() != null) {
            for (var callback : tools.getToolCallbacks()) {
                var definition = callback.getToolDefinition();
                total = add(total, estimator, definition.name(), definition.description(), definition.inputSchema());
            }
        }
        return total;
    }

    private static long add(long total, TokenCountEstimator estimator, String... fields) {
        for (String field : fields) {
            if (field != null && !field.isEmpty()) total = plus(total, estimator.estimate(field));
        }
        return total;
    }

    private static long plus(long total, long cost) {
        return cost < 0 || cost > Long.MAX_VALUE - total ? Long.MAX_VALUE : total + cost;
    }
}
