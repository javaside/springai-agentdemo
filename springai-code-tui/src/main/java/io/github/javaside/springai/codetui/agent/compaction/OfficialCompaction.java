package io.github.javaside.springai.codetui.agent.compaction;

import io.github.javaside.springai.codetui.agent.AgentTools;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.compaction.ChatModelSummarizer;
import org.springframework.ai.session.compaction.CompactionStrategy;
import org.springframework.ai.session.compaction.CompactionTrigger;
import org.springframework.ai.session.compaction.TokenCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;
import org.springframework.ai.tokenizer.TokenCountEstimator;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;

/** 只配置官方策略，轮次切点和归档范围完全交给 Spring AI。 */
public final class OfficialCompaction {
    private OfficialCompaction() {}

    public static CompactionTrigger trigger(long threshold, TokenCountEstimator estimator) {
        return TokenCountTrigger.builder().threshold(Math.toIntExact(threshold)).tokenCountEstimator(estimator).build();
    }

    public static CompactionStrategy auto(long targetBudget, ChatModel model, TokenCountEstimator estimator) {
        // targetBudget 已扣除媒体清单预留，剩余额度的一半留给摘要。
        return window(model, estimator).tokenBudget(Math.toIntExact(Math.max(1L, targetBudget / 2))).build();
    }

    public static CompactionStrategy manual(ChatModel model, TokenCountEstimator estimator) {
        return window(model, estimator).lastEvents(AgentTools.MANUAL_MAX_EVENTS_TO_KEEP).build();
    }

    private static WindowCompactionStrategy.Builder window(ChatModel model, TokenCountEstimator estimator) {
        return WindowCompactionStrategy.builder().tokenCountEstimator(estimator).summarizer(request -> {
            // 2.1.1 将 CancellationException 也折成空摘要（cancellationStopsCompaction 实测）。
            // 仅在本次同步摘要内记住取消，避免继续发主请求或污染其他会话。
            var cancelled = new AtomicReference<CancellationException>();
            ChatModel cancellable = prompt -> {
                try {
                    return model.call(prompt);
                } catch (CancellationException e) {
                    cancelled.set(e);
                    throw e;
                }
            };
            var summary = summarizer(cancellable).summarize(request);
            if (cancelled.get() != null) throw cancelled.get();
            if (Thread.currentThread().isInterrupted()) throw new CancellationException("摘要已取消");
            return summary;
        });
    }

    private static ChatModelSummarizer summarizer(ChatModel model) {
        return ChatModelSummarizer.builder(model)
                .systemPrompt("Summarize this conversation for continuation. Preserve decisions, constraints, "
                        + "completed work, pending tasks, errors, commands, and file paths. "
                        + "Keep the summary under 8000 tokens.")
                .chatOptions(ChatOptions.builder().maxTokens(8192).build())
                .eventFormatter(OfficialCompaction::format)
                .build();
    }

    private static String format(SessionEvent event) {
        if (!event.hasMessage()) return "";
        var message = event.getMessage();
        var text = new StringBuilder(message.getMessageType().name()).append(": ");
        if (message.getText() != null) text.append(message.getText());
        if (message instanceof AssistantMessage assistant) {
            assistant.getToolCalls().forEach(call -> text.append("\ntool_call ").append(call.name())
                    .append(' ').append(call.arguments()));
        } else if (message instanceof ToolResponseMessage tool) {
            tool.getResponses().forEach(result -> text.append("\ntool_result ").append(result.name())
                    .append(' ').append(result.responseData()));
        }
        return text.toString();
    }
}
