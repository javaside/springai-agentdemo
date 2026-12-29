package io.github.javaside.springai.codetui.agent.mcp;

import org.springframework.ai.tool.toolsearch.ToolReference;
import org.springframework.ai.tool.toolsearch.ToolSearchRequest;
import org.springframework.ai.tool.toolsearch.index.vectorstore.VectorToolIndex;
import org.springframework.ai.vectorstore.SimpleVectorStore;

import java.util.*;
import java.util.concurrent.TimeUnit;

/** 同一运行实例只共享文本向量和最近状态；不缓存其他派发的工具引用或权限。 */
final class SemanticSearch {
    private final String strategy;
    private final boolean strict;
    private final ToolEmbeddingModel model;
    private volatile String last;
    private volatile long retryAfter;

    private SemanticSearch(String strategy, boolean strict, ToolEmbeddingModel model) {
        this.strategy = strategy;
        this.strict = strict;
        this.model = model;
        last = model == null ? "lucene" : strategy + "（待首次语义查询）";
    }

    static SemanticSearch from(Map<String,String> env) {
        String mode = env.getOrDefault("CODETUI_TOOL_SEARCH_STRATEGY", "").strip().toLowerCase(Locale.ROOT);
        if (mode.isEmpty() || mode.equals("lucene")) return new SemanticSearch("lucene", false, null);
        if (!Set.of("vector", "hybrid").contains(mode)) {
            throw new IllegalArgumentException("工具检索策略仅支持 lucene、vector 或 hybrid");
        }
        String fallback = env.getOrDefault("CODETUI_EMBEDDING_FALLBACK", "lucene").strip();
        if (!Set.of("lucene", "strict").contains(fallback)) throw new IllegalArgumentException("降级策略仅支持 lucene 或 strict");
        return new SemanticSearch(mode, fallback.equals("strict"), new ToolEmbeddingModel(env));
    }

    String status() { return last; }
    boolean enabled() { return model != null; }

    // 生命周期与 Names 的单个授权快照一致。首次实际搜索才付出向量化成本。
    final class Scope {
        private VectorToolIndex vector;
        private synchronized List<ToolReference> query(ToolSearchRequest request, List<ToolReference> catalog) {
            if (vector == null) {
                var docs = catalog.stream().map(ref -> new ToolReference(ref.toolName(), null,
                        ref.toolName().replace('_', ' ') + "\n" + ref.summary())).toList();
                var candidate = new VectorToolIndex(SimpleVectorStore.builder(model).build());
                model.preload(docs.stream().map(ToolReference::summary).toList());
                candidate.indexTools(request.sessionId(), docs);
                vector = candidate;
            }
            return vector.search(request).toolReferences();
        }

        List<ToolReference> rank(ToolSearchRequest request, List<ToolReference> catalog, List<ToolReference> lexical) {
            if (retryAfter != 0 && System.nanoTime() < retryAfter) {
                if (strict) throw new IllegalStateException("Embedding 暂不可用，严格模式未降级");
                return lexical;
            }
            long start = System.nanoTime();
            try {
                var semantic = model.withinBudget(() -> query(request, catalog));
                var hits = strategy.equals("vector") ? semantic : fuse(lexical, semantic);
                synchronized (SemanticSearch.this) {
                    if (retryAfter == 0 || start >= retryAfter) {
                        retryAfter = 0;
                        last = strategy + " · " + model.label() + " · " + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) + " ms";
                    }
                }
                return hits;
            } catch (RuntimeException failure) {
                if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("向量检索已取消");
                String reason = failure instanceof ToolEmbeddingModel.Unavailable ? failure.getMessage() : "向量索引异常";
                synchronized (SemanticSearch.this) {
                    last = strategy + (strict ? " → 严格失败：" : " → 降级 lucene：") + reason;
                    retryAfter = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                    if (strict) throw new IllegalStateException(last);
                }
                return lexical;
            }
        }
    }

    /** 两种分数不可直接相加；只合并各榜排名，同分保留先出现的结果。 */
    static List<ToolReference> fuse(List<ToolReference> lexical, List<ToolReference> semantic) {
        Map<String,Double> scores = new HashMap<>();
        Map<String,ToolReference> refs = new LinkedHashMap<>();
        for (var list : List.of(lexical, semantic)) {
            int rank = 0;
            for (var ref : list) {
                refs.putIfAbsent(ref.toolName(), ref);
                scores.merge(ref.toolName(), 1.0 / (60 + ++rank), Double::sum);
            }
        }
        return refs.values().stream().sorted(Comparator.comparingDouble((ToolReference t) -> scores.get(t.toolName())).reversed()).toList();
    }
}
