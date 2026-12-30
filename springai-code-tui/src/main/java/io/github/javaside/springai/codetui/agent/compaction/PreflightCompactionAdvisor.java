package io.github.javaside.springai.codetui.agent.compaction;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.ai.session.compaction.CompactionStrategy;
import org.springframework.ai.tokenizer.TokenCountEstimator;
import org.springframework.core.Ordered;
import reactor.core.publisher.Flux;

import java.util.function.LongSupplier;

/** Compacts persisted history before SessionMemoryAdvisor loads it into the outbound prompt.
 *
 * <p><b>内部类型</b>：升 public 仅为跨包装配，勿在 agent 包外依赖。 */
public final class PreflightCompactionAdvisor implements StreamAdvisor {

    static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 999;

    private final SessionService sessions;
    private final LongSupplier threshold;
    private final TokenCountEstimator estimator;
    private final CompactionStrategy strategy;

    /**
     * <b>内部类型</b>：升 public 仅为跨包装配，勿在 agent 包外依赖。
     */
    public PreflightCompactionAdvisor(SessionService sessions, LongSupplier threshold,
                               TokenCountEstimator estimator, CompactionStrategy strategy) {
        this.sessions = sessions;
        this.threshold = threshold;
        this.estimator = estimator;
        this.strategy = strategy;
    }

    @Override public String getName() { return "preflightCompaction"; }
    @Override public int getOrder() { return ORDER; }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        return Flux.defer(() -> {
            Object value = request.context().get(SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY);
            if (value instanceof String sessionId && !sessionId.isBlank()
                    && sessions.findById(sessionId) != null) {
                var trigger = OfficialCompaction.trigger(threshold.getAsLong(), estimator);
                if (strategy instanceof NotifyingCompactionStrategy notifying) {
                    var listener = notifying.listener();
                    // 仅策略已返回时，后续提交异常才需在此补报；策略自身异常已通知。
                    var returned = new java.util.concurrent.atomic.AtomicBoolean();
                    org.springframework.ai.session.compaction.CompactionResult result;
                    try {
                        result = sessions.compact(sessionId, trigger, input -> {
                            returned.set(false);
                            var candidate = notifying.compact(input);
                            returned.set(true);
                            return candidate;
                        });
                    } catch (RuntimeException | Error e) {
                        if (returned.get()) listener.onCompactionFailed(String.valueOf(e.getMessage()));
                        throw e;
                    }
                    if (returned.get()) {
                        if (result.isUnchanged()) listener.onCompactionFailed(OfficialCompaction.unchangedMessage(result));
                        else listener.onCompactionFinished(result.coveredEventCount(), result.tokensEstimatedSaved());
                    }
                } else {
                    sessions.compact(sessionId, trigger, strategy);
                }
            }
            return chain.nextStream(request);
        });
    }
}
