package io.github.javaside.springai.codetui.agent.session;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import tools.jackson.databind.json.JsonMapper;

import java.util.*;
import java.util.function.ToIntFunction;

/** 单次主回合的内存账本。只留下名称与数字，不保留参数、响应或工具实例。 */
public final class ToolTurn {
    public static final String KEY = ToolTurn.class.getName();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public record Calls(int attempts, int exceptions) { }
    public record Summary(String outcome, int requests, int pool, int searches, int discovered, int loaded,
                          Map<String, Calls> calls, long peakTokens, long fullTokens, long onDemandTokens, boolean estimated) {
        public Summary { calls = Collections.unmodifiableMap(new LinkedHashMap<>(calls)); }
        public int called() { return calls.size(); }
        public int attempts() { return calls.values().stream().mapToInt(Calls::attempts).sum(); }
        public long savedTokens() { return fullTokens - onDemandTokens; }
    }

    private final ToIntFunction<String> estimator;
    private final Set<String> pool = new HashSet<>(), discovered = new HashSet<>(), loaded = new HashSet<>();
    private final Map<String, Calls> calls = new LinkedHashMap<>();
    private volatile Map<String, Long> costs = Map.of();
    private long peak, full, onDemand;
    private int requests, searches;
    private volatile boolean estimated = true;

    public ToolTurn(ToIntFunction<String> estimator) { this.estimator = estimator; }

    public static ToolTurn from(ToolContext context) {
        return context != null && context.getContext().get(KEY) instanceof ToolTurn turn ? turn : null;
    }

    // 分词失败不能抹去工具身份，也不能在 UI 取终态快照时阻塞取消。
    private long estimate(ToolDefinition definition) {
        try { return ToolCost.definitionTokens(definition, estimator); }
        catch (RuntimeException unavailable) { estimated = false; return 0; }
    }

    /** 每次 L2 重订阅使用新快照。分母只算本次仍获准的工具，不拿重载后的配置倒推。 */
    public void candidates(List<ToolCallback> tools) {
        Map<String, Long> next = new HashMap<>();
        for (var tool : tools) {
            try {
                var definition = tool.getToolDefinition();
                next.computeIfAbsent(definition.name(), ignored -> estimate(definition));
            } catch (RuntimeException unavailable) { estimated = false; }
        }
        synchronized (this) {
            pool.addAll(next.keySet());
            costs = next;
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
        long current = 0, entry = 0;
        Set<String> visible = new HashSet<>();
        if (!snapshot.isEmpty() && callbacks != null) for (var cb : callbacks) {
            try {
                var def = cb.getToolDefinition();
                if (def.name().equals("toolSearchTool")) entry += estimate(def);
                else if (snapshot.containsKey(def.name())) {
                    visible.add(def.name());
                    current += snapshot.get(def.name());
                }
            } catch (RuntimeException unavailable) { estimated = false; }
        }
        long total = snapshot.values().stream().mapToLong(Long::longValue).sum();
        synchronized (this) {
            requests++;
            loaded.addAll(visible);
            peak = Math.max(peak, current);
            full += total;
            onDemand += current + entry;
        }
    }

    /** 返回本次执行是否计入按需目标，避免续跑后同名常驻工具的异常串账。 */
    public synchronized boolean started(String name) {
        if (name.equals("ToolSearch")) {
            searches++;
            return false;
        }
        if (!costs.containsKey(name)) return false;
        calls.compute(name, (k, old) -> old == null
                ? new Calls(1, 0) : new Calls(old.attempts() + 1, old.exceptions()));
        return true;
    }

    /** 只记录执行回调抛出的异常，不推断普通返回文本中的业务结果。 */
    public synchronized void failed(String name) {
        calls.computeIfPresent(name, (k, old) -> new Calls(old.attempts(), old.exceptions() + 1));
    }

    public void found(String raw) {
        try {
            var refs = JSON.readTree(raw);
            if (refs == null || !refs.isArray()) return;
            synchronized (this) {
                for (var ref : refs) {
                    if (ref.isString() && costs.containsKey(ref.asString())) discovered.add(ref.asString());
                }
            }
        } catch (RuntimeException ignored) { /* 普通错误文本不是命中。 */ }
    }

    public synchronized Summary snapshot(String outcome) {
        return new Summary(outcome, requests, pool.size(), searches, discovered.size(), loaded.size(),
                calls, peak, full, onDemand, estimated);
    }
}
