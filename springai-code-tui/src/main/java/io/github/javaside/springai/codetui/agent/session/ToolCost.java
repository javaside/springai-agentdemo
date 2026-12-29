package io.github.javaside.springai.codetui.agent.session;

import java.util.List;
import java.util.function.ToIntFunction;
import org.springframework.ai.tool.ToolCallback;

/** 当前配置的定义文本估算，不包含模型协议封装和调用结果。 */
public record ToolCost(String source, int count, long tokens, boolean deferred) {
    public ToolCost(String source, int count, long tokens) { this(source, count, tokens, false); }
    public static ToolCost estimate(String source, List<ToolCallback> tools, ToIntFunction<String> estimator) {
        long tokens = 0;
        for (ToolCallback tool : tools) {
            tokens += definitionTokens(tool.getToolDefinition(), estimator);
        }
        return new ToolCost(source, tools.size(), tokens);
    }

    public static long definitionTokens(org.springframework.ai.tool.definition.ToolDefinition definition,
                                        ToIntFunction<String> estimator) {
        return (long) estimator.applyAsInt(definition.name()) + estimator.applyAsInt(definition.description())
                + estimator.applyAsInt(definition.inputSchema());
    }
}
