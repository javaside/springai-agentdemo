package io.github.javaside.springai.codetui.agent.session;

import java.util.List;
import java.util.function.ToIntFunction;
import org.springframework.ai.tool.ToolCallback;

/** 当前配置的定义文本估算，不包含模型协议封装和调用结果。 */
public record ToolCost(String source, int count, long tokens) {
    public static ToolCost estimate(String source, List<ToolCallback> tools, ToIntFunction<String> estimator) {
        long tokens = 0;
        for (ToolCallback tool : tools) {
            var definition = tool.getToolDefinition();
            tokens += estimator.applyAsInt(definition.name());
            tokens += estimator.applyAsInt(definition.description());
            tokens += estimator.applyAsInt(definition.inputSchema());
        }
        return new ToolCost(source, tools.size(), tokens);
    }
}
