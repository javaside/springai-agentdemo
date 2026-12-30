package io.github.javaside.springai.codetui.agent.compaction;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.compaction.CompactionRequest;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static io.github.javaside.springai.codetui.agent.compaction.PreflightCompactionAdvisorTest.LENGTH;
import static org.junit.jupiter.api.Assertions.*;

class SummaryAttemptGuardTest {
    private final SummaryAttemptGuard guard = new SummaryAttemptGuard();
    private final AtomicInteger calls = new AtomicInteger();
    private final ChatModel limited = p -> {
        calls.incrementAndGet();
        throw new IllegalArgumentException("context_length_exceeded");
    };

    @Test
    void sharedOverflowSkipsIdenticalPrompt() {
        var events = IntStream.range(0, 22).mapToObj(i -> SessionEvent.builder().sessionId("s")
                .message(new UserMessage(i < 2 ? "a".repeat(20000) : "x")).build()).toList();
        var request = CompactionRequest.of(Session.builder().id("s").build(), events);
        // 窗口须容纳全部 20 条短消息，含官方事件开销，否则两个入口归档的内容不同。
        var auto = OfficialCompaction.auto(2000, guard.wrap("s", "p", "m", 100, limited), LENGTH);
        var manual = OfficialCompaction.manual(guard.wrap("s", "p", "m", 100, limited), LENGTH);
        var first = auto.compact(request);
        var second = manual.compact(request);
        assertTrue(first.isUnchanged());
        assertTrue(second.isUnchanged());
        assertEquals(1, calls.get());
        assertTrue(OfficialCompaction.unchangedMessage(first).contains("输入超限"));
        assertTrue(OfficialCompaction.unchangedMessage(second).contains("跳过相同请求"));
        // 同历史不同窗口：实测自动预算 40 与手动分别生成 40484 / 40340 字符，不应误拦。
        OfficialCompaction.auto(40, guard.wrap("s", "p", "m", 100, limited), LENGTH).compact(request);
        assertEquals(2, calls.get());
    }

    @Test
    void changesAndEvictionAllowRetry() {
        var model = guard.wrap("s", "p", "m", 100, limited);
        var prompt = new Prompt("a");
        assertThrows(RuntimeException.class, () -> model.call(prompt));
        assertThrows(RuntimeException.class, () -> model.call(new Prompt("a")));
        assertEquals(1, calls.get());
        assertThrows(RuntimeException.class, () -> guard.wrap("s2", "p", "m", 100, limited).call(prompt));
        assertThrows(RuntimeException.class, () -> guard.wrap("s", "p2", "m", 100, limited).call(prompt));
        assertThrows(RuntimeException.class, () -> guard.wrap("s", "p", "m2", 100, limited).call(prompt));
        assertThrows(RuntimeException.class, () -> guard.wrap("s", "p", "m", 101, limited).call(prompt));
        assertThrows(RuntimeException.class, () -> model.call(new Prompt("a", ChatOptions.builder().maxTokens(8).build())));
        assertEquals(6, calls.get());
        IntStream.range(0, 128).forEach(i -> assertThrows(RuntimeException.class, () -> model.call(new Prompt("b" + i))));
        assertThrows(RuntimeException.class, () -> model.call(prompt));
        assertEquals(135, calls.get());
    }

    @Test
    void providerOptionsAllowRetryOnlyWhenChanged() {
        var model = guard.wrap("s", "p", "m", 100, limited);
        for (int i = 0; i < 2; i++) {
            var options = OpenAiChatOptions.builder().reasoningEffort("low").build();
            assertThrows(SummaryAttemptGuard.Failure.class, () -> model.call(new Prompt("a", options)));
        }
        assertEquals(1, calls.get());
        var high = OpenAiChatOptions.builder().reasoningEffort("high").build();
        assertThrows(SummaryAttemptGuard.Failure.class, () -> model.call(new Prompt("a", high)));
        assertEquals(2, calls.get());
        var budget = OpenAiChatOptions.builder().reasoningEffort("high")
                .extraBody(java.util.Map.of("thinking_budget", 1024)).build();
        assertThrows(SummaryAttemptGuard.Failure.class, () -> model.call(new Prompt("a", budget)));
        assertEquals(3, calls.get());
    }

    @Test void transientContextWindowIsRetried() {
        var model = guard.wrap("s", "p", "m", 100, p -> {
            calls.incrementAndGet();
            throw org.springframework.web.reactive.function.client.WebClientResponseException.create(
                    503, "context window unavailable", null, new byte[0], null);
        });
        for (int i = 0; i < 2; i++) assertThrows(RuntimeException.class, () -> model.call(new Prompt("a")));
        assertEquals(2, calls.get());
    }

    @Test void deepSeekNativeAndThinkingOptions() {
        var provider = new io.github.javaside.springai.codetui.agent.llm.DeepSeekProvider(null);
        var model = guard.wrap("s", "deepseek", "m", 100, limited);
        for (String effort : new String[]{"", "low", "high"}) {
            for (int i = 0; i < 2; i++) {
                var nativeOptions = effort.isEmpty() ? provider.options("m") : provider.options("m",
                        io.github.javaside.springai.codetui.agent.thinking.ThinkingConfig.enabledEffort(effort));
                var options = nativeOptions.mutate().maxTokens(8192).build();
                assertThrows(SummaryAttemptGuard.Failure.class, () -> model.call(new Prompt("a", options)));
            }
        }
        assertEquals(3, calls.get());
    }

    @Test void javaTimeExtraBodyIsStableButOpaqueOptionsNeverCollide() {
        var model = guard.wrap("s", "p", "m", 100, limited);
        for (Object value : java.util.List.of(java.time.Duration.ZERO, java.time.Duration.ZERO,
                java.time.Duration.ofSeconds(1), java.time.Instant.EPOCH, java.time.Instant.EPOCH,
                new Object(), new Object())) {
            var options = OpenAiChatOptions.builder().extraBody(java.util.Map.of("timeout", value)).build();
            assertThrows(SummaryAttemptGuard.Failure.class, () -> model.call(new Prompt("a", options)));
        }
        assertEquals(5, calls.get());
    }

    @Test
    void transientAndCancellationAreNeverCached() {
        var model = guard.wrap("s", "p", "m", 100, p -> {
            if (calls.incrementAndGet() <= 2) throw new CancellationException("context_length_exceeded");
            throw new IllegalArgumentException("timeout");
        });
        for (int i = 0; i < 2; i++) assertThrows(CancellationException.class, () -> model.call(new Prompt("a")));
        for (int i = 0; i < 2; i++) assertThrows(IllegalArgumentException.class, () -> model.call(new Prompt("a")));
        assertEquals(4, calls.get());
    }
}
