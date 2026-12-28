package io.github.javaside.springai.codetui.agent.mcp;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

/** 只在进入模型时物化定义，不把本次发现写回共享 ChatClient。 */
public record DiscoveryChatModel(ChatModel delegate) implements ChatModel {
    @Override public ChatOptions getOptions() { return delegate.getOptions(); }
    @Override public ChatResponse call(Prompt prompt) { return delegate.call(ToolSearch.visible(prompt)); }
    @Override public Flux<ChatResponse> stream(Prompt prompt) { return delegate.stream(ToolSearch.visible(prompt)); }
}
