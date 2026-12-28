package io.github.javaside.springai.codetui.agent.mcp;

import io.github.javaside.springai.codetui.agent.tools.TurnToolLimitWiring;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.*;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.*;
import reactor.core.publisher.Flux;
import static org.junit.jupiter.api.Assertions.*;

class ToolSearchLoopTest {
    static final String TARGET = "mcp__demo__read";
    static ToolCallback target(String name, AtomicInteger calls) {
        return new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return DefaultToolDefinition.builder().name(name).description("inspect file").inputSchema("{}").build();
            }
            public String call(String input) { calls.incrementAndGet(); return "done"; }
        };
    }

    @Test void blocking() { loop(false); }
    @Test void streaming() { loop(true); }

    private void loop(boolean stream) {
        var executions = new AtomicInteger();
        var step = new AtomicInteger();
        var model = new ChatModel() {
            public ChatOptions getOptions() { return ToolCallingChatOptions.builder().build(); }
            public Flux<ChatResponse> stream(Prompt prompt) { return Flux.just(call(prompt)); }
            public ChatResponse call(Prompt prompt) {
                var names = ((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks().stream()
                        .map(t -> t.getToolDefinition().name()).toList();
                int n = step.getAndIncrement();
                assertEquals(n == 0 || n == 3 ? List.of("ToolSearch") : List.of("ToolSearch", TARGET), names);
                assertEquals(n < 2 ? 0 : 1, executions.get());
                var search = new AssistantMessage.ToolCall("s", "function", "ToolSearch", "{\"query\":\"demo\"}");
                var read = new AssistantMessage.ToolCall("r" + n, "function", TARGET, "{}");
                var message = n < 2 ? AssistantMessage.builder().content("")
                        .toolCalls(n == 0 ? List.of(search, read) : List.of(read)).build() : new AssistantMessage("ok");
                return new ChatResponse(List.of(new Generation(message)));
            }
        };
        var client = ChatClient.builder(new DiscoveryChatModel(model), ObservationRegistry.NOOP, null, null,
                ToolCallingAdvisor.builder().toolCallingManager(TurnToolLimitWiring.create())).build();
        for (int i = 0; i < 2; i++) {
            var tool = new ToolSearch(Map.of("demo", List.of(target(TARGET, executions))), t -> t);
            var request = client.prompt().user("read").tools(tool);
            if (stream) request.stream().content().collectList().block();
            else request.call().content();
        }
        assertEquals(4, step.get());
    }
}
