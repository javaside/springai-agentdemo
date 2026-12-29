package io.github.javaside.springai.codetui.agent.mcp;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.*;
import org.springframework.ai.chat.client.advisor.toolsearch.ToolSearchToolCallingAdvisor;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.*;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.toolsearch.*;
import org.springframework.ai.tool.toolsearch.eviction.LruEvictionStrategy;
import org.springframework.ai.tool.toolsearch.index.lucene.LuceneToolIndex;
import java.util.*;
import java.util.function.UnaryOperator;

/** 仅供对照的官方循环扩展，常驻回调在这个测试夹具中固定。 */
final class DiscoveryCandidate extends ToolSearchToolCallingAdvisor {
    private final ToolCallback read;
    private final List<Boolean> historyAtSelection;
    private final UnaryOperator<ToolCallback> gate;
    private DiscoveryCandidate(ToolCallback read, ToolIndex index, ToolExecutionEligibilityChecker checker,
                               ToolCallingManager manager, List<Boolean> historyAtSelection, UnaryOperator<ToolCallback> gate,
                               String scopeKey) {
        super(manager,
                ToolCallingAdvisor.DEFAULT_ORDER, checker, index, " Search optional tools.", true, 5,
                true, scopeKey, new LruEvictionStrategy(8));
        this.read = read;
        this.historyAtSelection = historyAtSelection;
        this.gate = gate;
    }
    static final class Factory extends ToolCallingAdvisor.Builder<Factory> {
        private final ToolCallback read;
        private final ToolIndex index;
        private final List<Boolean> history;
        private final UnaryOperator<ToolCallback> gate;
        Factory(ToolCallback read, ToolIndex index, List<Boolean> history) {
            this(read, index, history, UnaryOperator.identity());
        }
        Factory(ToolCallback read, ToolIndex index, List<Boolean> history, UnaryOperator<ToolCallback> gate) {
            this.gate = gate;
            this.read = read;
            this.index = index;
            this.history = history;
        }
        private String scopeKey = MemoryAdvisor.CONVERSATION_ID;
        Factory scoped(String key) {
            scopeKey = key;
            return this;
        }
        @Override public DiscoveryCandidate build() {
            return new DiscoveryCandidate(read, index, getToolExecutionEligibilityChecker(),
                    getToolCallingManager(), history, gate, scopeKey);
        }
        @Override protected ToolCallingAdvisor.Builder<?> newCopy() {
            return new Factory(read, index, history, gate).scoped(scopeKey);
        }
    }
    @Override protected ChatClientRequest doBeforeCall(ChatClientRequest request, CallAdvisorChain chain) {
        return prepare(request, r -> super.doBeforeCall(r, chain));
    }

    @Override protected ChatClientRequest doBeforeStream(ChatClientRequest request, StreamAdvisorChain chain) {
        return prepare(request, r -> super.doBeforeStream(r, chain));
    }

    private ChatClientRequest prepare(ChatClientRequest request, UnaryOperator<ChatClientRequest> select) {
        var original = request.prompt();
        historyAtSelection.add(original.getInstructions().stream().anyMatch(ToolResponseMessage.class::isInstance));
        // 仅过滤提供给父类解析的视图，避免破坏模型要求的 tool_call/response 配平。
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
        var selected = select.apply(request.mutate().prompt(new Prompt(view, original.getOptions())).build());
        var options = (ToolCallingChatOptions) selected.prompt().getOptions();
        List<ToolCallback> callbacks = new ArrayList<>(options.getToolCallbacks());
        // 只有权限、事件、Hooks 使用旧注册名；父类仍按官方名解析工具响应。
        callbacks.replaceAll(callback -> {
            if (!"toolSearchTool".equals(callback.getToolDefinition().name())) return callback;
            var local = new io.github.javaside.springai.codetui.agent.tools.RenamedToolCallback(callback, "ToolSearch", null);
            return new io.github.javaside.springai.codetui.agent.tools.RenamedToolCallback(gate.apply(local), "toolSearchTool", null);
        });
        callbacks.add(read);
        return selected.mutate().prompt(original.mutate().chatOptions(options.mutate().toolCallbacks(callbacks).build()).build()).build();
    }

    private static final tools.jackson.databind.ObjectMapper JSON = tools.jackson.databind.json.JsonMapper.builder()
            .enable(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    static boolean validReferences(String value) {
        if (value == null || value.isBlank()) return false;
        try {
            var parsed = JSON.readTree(value);
            if (!parsed.isArray()) return false;
            for (var ref : parsed) if (!ref.isString() || ref.asString().isBlank()) return false;
            return true;
        } catch (tools.jackson.core.JacksonException malformed) {
            return false;
        }
    }

    static final class Names implements ToolIndex {
        private final LuceneToolIndex delegate;
        Names() { this(new LuceneToolIndex()); }
        Names(LuceneToolIndex delegate) { this.delegate = delegate; }
        public void indexTool(String scope, ToolReference ref) {
            String name = ref.toolName();
            int separator = name.lastIndexOf("__");
            String shortName = separator < 0 ? name : name.substring(separator + 2);
            delegate.indexTool(scope, new ToolReference(name, ref.relevanceScore(),
                    ref.summary() + " " + shortName.replace('_', ' ')));
        }
        public ToolSearchResponse search(ToolSearchRequest request) { return delegate.search(request); }
        public void clearIndex(String scope) { delegate.clearIndex(scope); }
    }
}
