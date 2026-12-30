package io.github.javaside.springai.codetui.agent.compaction;

import io.github.javaside.springai.codetui.agent.seam.AgentListener;
import org.springframework.ai.session.compaction.CompactionRequest;
import org.springframework.ai.session.compaction.CompactionResult;
import org.springframework.ai.session.compaction.CompactionStrategy;

/** 触发器命中才通知开始。策略看不到仓库提交结果，终态由预检入口负责。 */
public final class NotifyingCompactionStrategy implements CompactionStrategy {
    private final CompactionStrategy delegate;
    private final AgentListener listener;
    private final String reason;

    public NotifyingCompactionStrategy(CompactionStrategy delegate, AgentListener listener, String reason) {
        this.delegate = delegate;
        this.listener = listener;
        this.reason = reason;
    }

    AgentListener listener() { return listener; }

    @Override
    public CompactionResult compact(CompactionRequest request) {
        listener.onCompactionStarted(reason);
        try {
            return delegate.compact(request);
        } catch (RuntimeException | Error e) {
            listener.onCompactionFailed(String.valueOf(e.getMessage()));
            throw e;
        }
    }
}
