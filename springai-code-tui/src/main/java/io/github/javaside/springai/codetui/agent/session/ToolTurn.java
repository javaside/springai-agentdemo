package io.github.javaside.springai.codetui.agent.session;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.json.JsonMapper;

import java.util.*;
import java.util.function.ToIntFunction;

/** 单次主回合的内存账本。只留下去重名称与数字，不保留参数、响应或工具实例。 */
public final class ToolTurn {
    public static final String KEY = ToolTurn.class.getName();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    public record Summary(String outcome, int requests, int pool, int searches, int discovered, int loaded,
                          int called, long peakTokens, long fullTokens, long onDemandTokens, boolean estimated) {
        public long savedTokens() { return fullTokens - onDemandTokens; }
    }

    private final ToIntFunction<String> estimator;
    private final Set<String> pool = new HashSet<>(), discovered = new HashSet<>(), loaded = new HashSet<>(), called = new HashSet<>();
    private volatile Map<String, Long> costs = Map.of();
    private long peak, full, onDemand;
    private int requests, searches;
    private boolean estimated = true;

    public ToolTurn(ToIntFunction<String> estimator) { this.estimator = estimator; }

    public static ToolTurn from(ToolContext context) {
        return context != null && context.getContext().get(KEY) instanceof ToolTurn turn ? turn : null;
    }

    /** 每次 L2 重订阅使用新快照。分母只算本次仍获准的工具，不拿重载后的配置倒推。 */
    public void candidates(List<ToolCallback> tools) {
        Map<String, Long> next = new HashMap<>();
        try {
            for (var tool : tools) {
                var definition = tool.getToolDefinition();
                next.computeIfAbsent(definition.name(), ignored -> ToolCost.definitionTokens(definition, estimator));
            }
            synchronized (this) {
                pool.addAll(next.keySet());
                costs = next;
            }
        } catch (RuntimeException unavailable) {
            synchronized (this) { estimated = false; costs = Map.of(); }
        }
    }

    /** 在所有 Advisor 完成后观察最终模型参数，而不是用搜索结果推算。 */
    public static void observe(Prompt prompt) {
        if (prompt.getOptions() instanceof ToolCallingChatOptions options && options.getToolContext() != null
                && options.getToolContext().get(KEY) instanceof ToolTurn turn) {
            turn.request(options.getToolCallbacks());
        }
    }

    void request(List<ToolCallback> callbacks) {
        var snapshot = costs;
        if (snapshot.isEmpty()) {
            synchronized (this) { requests++; }
            return;
        }
        long current = 0, entry = 0;
        Set<String> visible = new HashSet<>();
        try {
            for (var cb : callbacks) {
                var def = cb.getToolDefinition();
                if (def.name().equals("toolSearchTool")) entry += ToolCost.definitionTokens(def, estimator);
                else if (snapshot.containsKey(def.name())) {
                    visible.add(def.name());
                    current += snapshot.get(def.name());
                }
            }
            long total = snapshot.values().stream().mapToLong(Long::longValue).sum();
            synchronized (this) {
                requests++;
                loaded.addAll(visible);
                peak = Math.max(peak, current);
                full += total;
                onDemand += current + entry;
            }
        } catch (RuntimeException unavailable) {
            synchronized (this) { requests++; estimated = false; }
        }
    }

    public synchronized void started(String name) {
        if (name.equals("ToolSearch")) searches++;
        else if (costs.containsKey(name)) called.add(name);
    }

    public synchronized void found(String raw) {
        try {
            var refs = JSON.readTree(raw);
            if (refs != null && refs.isArray()) for (var ref : refs) {
                if (ref.isString() && costs.containsKey(ref.asString())) discovered.add(ref.asString());
            }
        } catch (RuntimeException ignored) { /* 普通错误文本不是命中。 */ }
    }

    public synchronized Summary snapshot(String outcome) {
        return new Summary(outcome, requests, pool.size(), searches, discovered.size(), loaded.size(),
                called.size(), peak, full, onDemand, estimated);
    }
}
