package io.github.javaside.springai.codetui.agent.llm;

import io.github.javaside.springai.codetui.agent.media.ImageProfile;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.util.MimeTypeUtils;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RequestBudgetChatModelTest {
    private final AtomicInteger sent = new AtomicInteger();
    private final ChatModel raw = new ChatModel() {
        @Override public ChatResponse call(Prompt p) {
            sent.incrementAndGet();
            return new ChatResponse(List.of());
        }
        @Override public Flux<ChatResponse> stream(Prompt p) { return Flux.just(call(p)); }
    };

    @Test
    void limitsAfterVisionEvenWithoutCompaction() {
        var model = RequestBudgetChatModel.wrap(raw, p -> p.getContents().length(), p -> 10000);
        model.call(new Prompt("a".repeat(9000)));
        assertThrows(RequestBudgetChatModel.Rejected.class,
                () -> model.stream(new Prompt("a".repeat(9001))).blockLast());
        assertEquals(1, sent.get());
    }

    @Test
    void reservesExplicitOrRoundedCappedDefaultWithoutOverflow() {
        var p = new Prompt("ok");
        var explicit = new Prompt("ok", ChatOptions.builder().maxTokens(1).build());
        var model = RequestBudgetChatModel.wrap(raw, x -> 9, x -> 11);
        RequestBudgetChatModel.wrap(raw, x -> 10, x -> 11).stream(explicit).blockLast();
        assertThrows(RequestBudgetChatModel.Rejected.class,
                () -> RequestBudgetChatModel.wrap(raw, x -> 0, x -> Long.MIN_VALUE).call(p));
        model.call(p);
        assertThrows(RequestBudgetChatModel.Rejected.class,
                () -> RequestBudgetChatModel.wrap(raw, x -> 10, x -> 11).call(p));
        RequestBudgetChatModel.wrap(raw, x -> 91808, x -> 100000).call(p);
        assertThrows(RequestBudgetChatModel.Rejected.class,
                () -> RequestBudgetChatModel.wrap(raw, x -> 91809, x -> 100000).call(p));
        assertThrows(RequestBudgetChatModel.Rejected.class,
                () -> RequestBudgetChatModel.wrap(raw, x -> Long.MAX_VALUE, x -> Long.MAX_VALUE).call(p));
        assertEquals(3, sent.get());
    }

    private static AssistantMessage call(String args) {
        return AssistantMessage.builder().content("").toolCalls(List.of(
                new AssistantMessage.ToolCall("a", "function", "read", args))).build();
    }

    private static ToolResponseMessage result(String text) {
        return ToolResponseMessage.builder().responses(List.of(
                new ToolResponseMessage.ToolResponse("a", "read", text))).build();
    }

    @Test
    void validatesEachContinuationBeforeSending() {
        var estimator = new JTokkitTokenCountEstimator();
        var model = RequestBudgetChatModel.wrap(raw,
                p -> RequestBudgetChatModel.estimate(p, estimator, ImageProfile.forProvider("openai")), p -> 100);
        var user = new UserMessage("go");
        var call = call("{}");
        var result = result("done");
        model.stream(new Prompt(List.of(user, call, result))).blockLast();
        String big = " abc".repeat(120);
        for (Prompt p : List.of(new Prompt(List.of(user, result)), new Prompt(List.of(user, call)),
                new Prompt(List.of(call, user, result)), new Prompt(List.of(call, result, result)),
                new Prompt(List.of(user, call(big), result)), new Prompt(List.of(user, call, result(big))),
                new Prompt(List.of(new SystemMessage(big), user)), new Prompt(List.of(new AssistantMessage(big), user)),
                new Prompt(big))) {
            assertThrows(RequestBudgetChatModel.Rejected.class, () -> model.stream(p).blockLast());
        }
        assertEquals(1, sent.get());
    }

    @Test
    void includesDeliveredImagesAndToolDefinitions() {
        var estimator = new JTokkitTokenCountEstimator();
        var model = RequestBudgetChatModel.wrap(raw,
                p -> RequestBudgetChatModel.estimate(p, estimator, ImageProfile.forProvider("openai")), p -> 50);
        var image = Media.builder().mimeType(MimeTypeUtils.IMAGE_PNG).data(new byte[]{1}).build();
        var withImage = new Prompt(UserMessage.builder().text("ok").media(List.of(image)).build());
        var tool = new ToolCallback() {
            @Override public String call(String input) { throw new AssertionError(); }
            @Override public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("read").description("read")
                        .inputSchema("{\"description\":\"" + " abc".repeat(60) + "\"}").build();
            }
        };
        var withTool = new Prompt("ok", ToolCallingChatOptions.builder().toolCallbacks(List.of(tool)).build());
        model.call(new Prompt("ok"));
        assertThrows(RequestBudgetChatModel.Rejected.class, () -> model.call(withImage));
        assertThrows(RequestBudgetChatModel.Rejected.class, () -> model.call(withTool));
        assertEquals(1, sent.get());
    }
}
