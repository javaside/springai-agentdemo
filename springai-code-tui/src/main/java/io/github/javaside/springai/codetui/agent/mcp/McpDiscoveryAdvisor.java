package io.github.javaside.springai.codetui.agent.mcp;

import io.github.javaside.springai.codetui.agent.tools.RenamedToolCallback;
import io.github.javaside.springai.codetui.agent.tools.TurnToolLimitWiring;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.client.advisor.toolsearch.ToolSearchToolCallingAdvisor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolExecutionEligibilityChecker;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.ai.tool.toolsearch.*;
import org.springframework.ai.tool.toolsearch.eviction.LruEvictionStrategy;
import org.springframework.ai.tool.toolsearch.index.lucene.LuceneToolIndex;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.*;
import java.util.function.UnaryOperator;

/** 仅在本次授权快照存在延迟工具时挂载；由官方 Advisor 管理索引指纹、发现和执行循环。 */
public final class McpDiscoveryAdvisor extends ToolSearchToolCallingAdvisor implements AutoCloseable {
    public static final String SCOPE = McpDiscoveryAdvisor.class.getName() + ".scope";
    private static final String SNAPSHOT = McpDiscoveryAdvisor.class.getName() + ".snapshot";
    private static final int LIMIT = 5;
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    public static final String POLICY_NAME = "ToolSearch";
    /** 仅在装配与官方初始化之间传递本轮授权清单。它不是可执行的搜索器。 */
    record Deferred(List<ToolCallback> candidates, Map<String, String> owners,
                    UnaryOperator<ToolCallback> gate, ToolDefinition definition,
                    java.util.function.Predicate<String> valid) implements ToolCallback {
        Deferred { candidates = List.copyOf(candidates); owners = Map.copyOf(owners); }
        public ToolDefinition getToolDefinition() { return definition; }
        public String call(String input) { throw new IllegalStateException("延迟工具必须经官方 Advisor 解析"); }
    }
    Deferred deferred(List<ToolCallback> tools, UnaryOperator<ToolCallback> gate) {
        return deferred(tools, Map.of(), gate);
    }
    public Deferred deferred(List<ToolCallback> tools, Map<String, String> owners, UnaryOperator<ToolCallback> gate) {
        return new Deferred(tools, owners, gate, searchDefinition, name -> true);
    }
    public ToolCallback deferred(List<ToolCallback> tools, Map<String,String> owners, UnaryOperator<ToolCallback> gate,
                                 java.util.function.Predicate<String> valid) {
        return new Deferred(tools, owners, gate, searchDefinition, valid);
    }
    public static boolean required(List<ToolCallback> tools) { return tools.stream().anyMatch(Deferred.class::isInstance); }
    private record Snapshot(List<ToolCallback> direct, Deferred search) { }

    private final Names index;
    private final ToolDefinition searchDefinition;

    private McpDiscoveryAdvisor(ToolExecutionEligibilityChecker checker, Names index) {
        super(TurnToolLimitWiring.create(), ToolCallingAdvisor.DEFAULT_ORDER, checker, index,
                "\nUse toolSearchTool to discover optional tools by service, name or capability. "
                + "Call a discovered tool by its full name in the next request.", true, index.maxResults, true,
                SCOPE, new LruEvictionStrategy(32));
        this.index = index;
        this.searchDefinition = MethodToolCallbackProvider.builder().toolObjects(new ToolSearchTool(index, index.maxResults))
                .build().getToolCallbacks()[0].getToolDefinition();
    }

    private static final class Builder extends ToolCallingAdvisor.Builder<Builder> {
        private final Names names;
        Builder(SemanticSearch settings) { this(settings, LIMIT); }
        Builder(SemanticSearch settings, int limit) { names = new Names(settings, limit); }
        @Override public McpDiscoveryAdvisor build() { return new McpDiscoveryAdvisor(getToolExecutionEligibilityChecker(), names); }
    }
    /** 跨回合只共享语义服务状态和冷却时间，不共享 Lucene 索引或授权回调。 */
    public static final class Factory {
        private final SemanticSearch settings;
        private final int limit;
        public Factory(Map<String,String> env, int limit) {
            this.settings = SemanticSearch.from(env);
            this.limit = limit;
        }
        public McpDiscoveryAdvisor open() { return new Builder(settings, limit).build(); }
        public String status() { return settings.status(); }
    }
    public static McpDiscoveryAdvisor create(Map<String,String> env, int limit) {
        return new Builder(SemanticSearch.from(env), limit).build();
    }
    public static McpDiscoveryAdvisor create() { return create(Map.of()); }
    static McpDiscoveryAdvisor create(Map<String,String> env) { return new Builder(SemanticSearch.from(env)).build(); }
    public McpDiscoveryAdvisor newDispatch() { return new Builder(index.settings, index.maxResults).build(); }
    public String status() { return index.settings.status(); }
    ToolDefinition definition() { return searchDefinition; }
    /** 没有候选也提供相同的输入契约；不建立索引、不触发向量请求。 */
    public ToolCallback emptySearch() {
        var definition = searchDefinition;
        return new ToolCallback() {
            public ToolDefinition getToolDefinition() { return definition; }
            public String call(String input) { return "[]"; }
            public String call(String input, org.springframework.ai.chat.model.ToolContext context) { return "[]"; }
        };
    }
    public void close() {
        try { index.delegate.close(); }
        catch (java.io.IOException error) {
            org.slf4j.LoggerFactory.getLogger(McpDiscoveryAdvisor.class).warn("关闭工具索引失败", error);
        }
    }

    @Override protected ChatClientRequest doInitializeLoop(ChatClientRequest request, CallAdvisorChain chain) {
        return bindOwners(super.doInitializeLoop(indexOnly(request), chain));
    }
    @Override protected ChatClientRequest doInitializeLoopStream(ChatClientRequest request, StreamAdvisorChain chain) {
        return bindOwners(super.doInitializeLoopStream(indexOnly(request), chain));
    }

    private ChatClientRequest bindOwners(ChatClientRequest request) {
        // 官方索引指纹只有名称和描述。即便复用旧索引，重载配置后服务边界也可能变化。
        var snapshot = (Snapshot) request.context().get(SNAPSHOT);
        index.valid = snapshot.search().valid();
        index.bind((String) request.context().get(SCOPE), snapshot.search().owners());
        return request;
    }

    private ChatClientRequest indexOnly(ChatClientRequest request) {
        var options = (ToolCallingChatOptions) request.prompt().getOptions();
        var all = options.getToolCallbacks();
        var search = all.stream().filter(Deferred.class::isInstance).map(Deferred.class::cast).findFirst().orElseThrow();
        var direct = all.stream().filter(t -> !(t instanceof Deferred)).toList();
        if (options.getToolContext() != null && options.getToolContext().get(
                io.github.javaside.springai.codetui.agent.session.ToolTurn.KEY) instanceof io.github.javaside.springai.codetui.agent.session.ToolTurn turn) {
            turn.candidates(search.candidates());
        }
        request.context().put(SNAPSHOT, new Snapshot(direct, search));
        var optional = options.mutate().toolCallbacks(search.candidates()).build();
        return request.mutate().prompt(request.prompt().mutate().chatOptions(optional).build()).build();
    }

    @Override protected ChatClientRequest doBeforeCall(ChatClientRequest request, CallAdvisorChain chain) {
        return prepare(request, r -> super.doBeforeCall(r, chain));
    }
    @Override protected ChatClientRequest doBeforeStream(ChatClientRequest request, StreamAdvisorChain chain) {
        return prepare(request, r -> super.doBeforeStream(r, chain));
    }

    private ChatClientRequest prepare(ChatClientRequest request, UnaryOperator<ChatClientRequest> select) {
        var original = request.prompt();
        var snapshot = (Snapshot) request.context().get(SNAPSHOT);
        // 搜索被拒、限流或同批工具失败时，2.1.1 会把错误文本当作 JSON 名单解析。
        // 只给选择器过滤后的引用，原始消息和调用 ID 必须原样交还模型。
        List<Message> view = new ArrayList<>();
        for (Message message : original.getInstructions()) {
            if (!(message instanceof ToolResponseMessage result)) {
                view.add(message);
                continue;
            }
            var valid = result.getResponses().stream().filter(r -> !"toolSearchTool".equalsIgnoreCase(r.name())
                    || validReferences(r.responseData())).toList();
            if (!valid.isEmpty()) view.add(ToolResponseMessage.builder().responses(valid).build());
        }
        var selected = select.apply(request.mutate().prompt(original.mutate().messages(view).build()).build());
        var options = (ToolCallingChatOptions) selected.prompt().getOptions();
        List<ToolCallback> callbacks = new ArrayList<>(snapshot.direct());
        options.getToolCallbacks().stream().sorted(Comparator.comparing(t -> t.getToolDefinition().name())).forEach(t -> {
            if ("toolSearchTool".equals(t.getToolDefinition().name())) {
                var local = new RenamedToolCallback(t, POLICY_NAME, null);
                callbacks.add(new RenamedToolCallback(snapshot.search().gate().apply(local), "toolSearchTool", null));
            } else if (snapshot.search().valid().test(t.getToolDefinition().name())) callbacks.add(t);
        });
        return selected.mutate().prompt(original.mutate().chatOptions(options.mutate().toolCallbacks(callbacks).build()).build()).build();
    }

    static boolean validReferences(String value) {
        if (value == null || value.isBlank()) return false;
        try {
            var parsed = JSON.readTree(value);
            if (!parsed.isArray()) return false;
            for (var ref : parsed) if (!ref.isString() || ref.asString().isBlank()) return false;
            return true;
        } catch (JacksonException malformed) { return false; }
    }

    /** 完整名始终是身份；补充分词文本，避免短名相同的服务互相覆盖。 */
    static final class Names implements ToolIndex {
        Names() { this(SemanticSearch.from(Map.of())); }
        private final SemanticSearch settings;
        private record Catalog(List<ToolReference> refs, SemanticSearch.Scope vectors, Map<String, String> owners) { }

        private synchronized void bind(String scope, Map<String, String> owners) {
            if (scope == null) return;
            originals.computeIfPresent(scope, (id, old) -> old.owners().equals(owners) ? old
                    : new Catalog(old.refs(), old.vectors(), owners));
        }

        private static String owner(String name, Catalog catalog) {
            String server = catalog.owners().get(name);
            if (server != null) return server;
            // 独立使用 ToolIndex 时只有注册名，约定最后一个分隔符之前为服务名。
            int split = name.lastIndexOf("__");
            return name.startsWith("mcp__") && split > 5 ? name.substring(5, split) : "";
        }
        private final int maxResults;
        Names(SemanticSearch settings) { this(settings, LIMIT); }
        Names(SemanticSearch settings, int maxResults) { this.settings = settings; this.maxResults = maxResults; }
        // 小集合内所有工具命中同一个词时得分可能只有 0.166，低于默认阈值 0.25。
        private final LuceneToolIndex delegate = new LuceneToolIndex(0.0f);
        private static ToolReference document(ToolReference ref) {
            String name = ref.toolName();
            String text = name.startsWith("mcp__") ? name.substring(5) : name;
            int split = text.indexOf("__");
            if (split >= 0) text = text.substring(split + 2) + " " + text.substring(0, split);
            // 注册名不含空格。最后一个词保留完整身份，前面的操作和服务名参与 Lucene 名称评分。
            return new ToolReference(text.replace('_', ' ') + " " + name, ref.relevanceScore(), ref.summary());
        }
        // 词频评分不能保证精确名称排第一；按作用域保留原始身份，也避免把索引文本发给模型。
        private final Map<String, Catalog> originals = new java.util.concurrent.ConcurrentHashMap<>();
        public synchronized void indexTool(String scope, ToolReference ref) {
            var all = new ArrayList<ToolReference>();
            var current = originals.get(scope);
            if (current != null) all.addAll(current.refs());
            all.removeIf(t -> t.toolName().equals(ref.toolName()));
            all.add(ref);
            indexTools(scope, all);
        }
        @Override public synchronized void indexTools(String scope, List<ToolReference> refs) {
            // 批量输入是本次允许的全集，不能追加上一次已撤销的工具。
            clearIndex(scope);
            if (refs.isEmpty()) return;
            delegate.indexTools(scope, refs.stream().map(Names::document).toList());
            originals.put(scope, new Catalog(List.copyOf(refs), settings.enabled() ? settings.new Scope() : null, Map.of()));
        }
        private volatile java.util.function.Predicate<String> valid = name -> true;
        public ToolSearchResponse search(ToolSearchRequest request) {
            var response = rank(request);
            var active = response.toolReferences().stream().filter(ref -> valid.test(ref.toolName())).toList();
            return active.size() == response.toolReferences().size() ? response :
                    new ToolSearchResponse(active, active.size(), null);
        }
        private ToolSearchResponse rank(ToolSearchRequest request) {
            String query = Objects.toString(request.query(), "").strip();
            if (!query.startsWith("mcp__")) query = query.replace('_', ' ');
            if (query.isBlank()) return new ToolSearchResponse(List.of(), 0, null);
            int limit = request.maxResults() == null ? maxResults : Math.max(1, Math.min(maxResults, request.maxResults()));
            var current = originals.get(request.sessionId());
            if (current == null) return new ToolSearchResponse(List.of(), 0, null);
            var catalog = current.refs();
            Map<String, ToolReference> ranked = new LinkedHashMap<>();
            // 完整服务名是范围限定，不应靠其他工具说明里的同义片段填满五项。
            String raw = request.query().strip();
            String alias = org.springframework.ai.mcp.McpToolUtils.format(raw.replace(' ', '_'));
            Map<String, ToolReference> service = new LinkedHashMap<>();
            Map<String, ToolReference> aliases = new LinkedHashMap<>();
            for (var ref : catalog) {
                String name = ref.toolName();
                if (name.equals(raw)) return new ToolSearchResponse(List.of(ref), 1, null);
                String server = owner(name, current);
                String formatted = org.springframework.ai.mcp.McpToolUtils.format(server);
                if (server.equals(raw)) service.put(name, ref);
                else if (!alias.isEmpty() && formatted.equalsIgnoreCase(alias)) aliases.put(name, ref);
                String operation = McpRegistry.shortName("mcp__" + formatted + "__", name);
                if (operation.replace('_', ' ').equalsIgnoreCase(query)) ranked.put(name, ref);
            }
            if (service.isEmpty()) service.putAll(aliases);
            boolean serviceOnly = !service.isEmpty();
            if (serviceOnly) ranked.clear(); // 服务名与操作短名冲突时优先限定服务，仍可用完整注册名直达。
            var hits = delegate.search(new ToolSearchRequest(request.sessionId(), query,
                    serviceOnly ? catalog.size() : limit, request.categoryFilter()));
            List<ToolReference> candidates = new ArrayList<>();
            for (var ref : hits.toolReferences()) {
                String key = ref.toolName();
                String name = key.substring(key.lastIndexOf(' ') + 1);
                if (serviceOnly && !service.containsKey(name)) continue;
                candidates.add(new ToolReference(name, ref.relevanceScore(), ref.summary()));
            }
            var scope = current.vectors();
            if (scope != null && !serviceOnly && ranked.isEmpty()) {
                candidates = scope.rank(new ToolSearchRequest(request.sessionId(), query, limit, null), catalog, candidates);
            }
            for (var ref : candidates) ranked.putIfAbsent(ref.toolName(), ref);
            if (serviceOnly) service.forEach(ranked::putIfAbsent);
            if (originals.get(request.sessionId()) != current) return new ToolSearchResponse(List.of(), 0, null);
            return new ToolSearchResponse(ranked.values().stream().limit(limit).toList(), ranked.size(), hits.searchMetadata());
        }
        public synchronized void clearIndex(String scope) {
            originals.remove(scope);
            delegate.clearIndex(scope);
        }
    }
}
