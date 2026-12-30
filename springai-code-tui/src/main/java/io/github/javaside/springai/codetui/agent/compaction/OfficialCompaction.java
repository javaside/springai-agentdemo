package io.github.javaside.springai.codetui.agent.compaction;

import io.github.javaside.springai.codetui.agent.AgentTools;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.compaction.ChatModelSummarizer;
import org.springframework.ai.session.compaction.CompactionResult;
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
        int budget = Math.toIntExact(Math.max(1L, targetBudget / 2));
        return window(model, estimator, builder -> builder.tokenBudget(budget));
    }

    public static CompactionStrategy manual(ChatModel model, TokenCountEstimator estimator) {
        return window(model, estimator, builder -> builder.lastEvents(AgentTools.MANUAL_MAX_EVENTS_TO_KEEP));
    }

    private static CompactionStrategy window(ChatModel model, TokenCountEstimator estimator,
            java.util.function.Consumer<WindowCompactionStrategy.Builder> configure) {
        return request -> {
            // 2.1.1 把异常（含取消）和空摘要都折成 unchanged。只记录本次调用，不能靠结果猜是否调过模型。
            var failure = new AtomicReference<RuntimeException>();
            var attempted = new java.util.concurrent.atomic.AtomicBoolean();
            var builder = WindowCompactionStrategy.builder().tokenCountEstimator(estimator);
            configure.accept(builder);
            var result = builder.summarizer(summarizer(prompt -> {
                attempted.set(true);
                try {
                    return model.call(prompt);
                } catch (RuntimeException e) {
                    failure.set(e);
                    throw e;
                }
            })).build().compact(request);
            if (failure.get() instanceof CancellationException cancelled) throw cancelled;
            if (Thread.currentThread().isInterrupted()) throw new CancellationException("摘要已取消");
            if (!result.isUnchanged() || !attempted.get()) return result;
            String reason = failure.get() instanceof SummaryAttemptGuard.Failure rejected ? rejected.getMessage()
                    : failure.get() == null ? "模型返回空摘要" : "摘要失败，请稍后重试";
            return new CompactionResult(result.coveredEvents(),
                    result.pinnedEvents(), result.preservedEvents(), result.summary(), result.tokensEstimatedSaved(), reason);
        };
    }

    public static String unchangedMessage(CompactionResult result) {
        return java.util.Objects.equals(result.strategy(), CompactionResult.unchanged().strategy())
                ? "无需压缩：没有可归档的完整轮次" : result.strategy();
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
