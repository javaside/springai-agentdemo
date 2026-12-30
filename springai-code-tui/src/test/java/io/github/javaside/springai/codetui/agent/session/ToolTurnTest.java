package io.github.javaside.springai.codetui.agent.session;

import io.github.javaside.springai.codetui.agent.CodingAgent;
import io.github.javaside.springai.codetui.agent.llm.StreamInterruptedException;
import io.github.javaside.springai.codetui.agent.seam.StubListener;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.MediaContent;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.tokenizer.TokenCountEstimator;
import reactor.core.publisher.Flux;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import static org.junit.jupiter.api.Assertions.*;

class ToolTurnTest {
    private static ToolCallback tool(String name) {
        return new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name(name).description("d").inputSchema("{}").build();
            }
            public String call(String input) { throw new AssertionError(); }
        };
    }
    @Test void emptyPoolStillPaysForSelectedSearch() {
        var turn = new ToolTurn(String::length);
        turn.request(List.of(tool("toolSearchTool")));
        turn.started("ToolSearch");
        var stats = turn.snapshot("完成");
        assertEquals(0, stats.pool());
        assertEquals(1, stats.searches());
        assertEquals(17, stats.onDemandTokens());
    }
    @Test void countsDifferentStagesAndDeductsSearchFromEveryRequest() {
        var turn = new ToolTurn(String::length);
        var a = tool("a");
        var search = tool("toolSearchTool");
        turn.candidates(List.of(a, tool("bb")));
        turn.request(List.of(search));
        turn.started("ToolSearch");
        turn.found("[\"a\",\"bb\",\"a\",\"denied\"]");
        turn.request(List.of(search, a, tool("Read")));
        turn.started("a");
        turn.started("a");
        turn.started("Read");
        turn.request(List.of(search, a));
        // 每包全量 4+5，入口 14+3；后两包各加载 4。
        var snapshot = turn.snapshot("完成");
        assertEquals(new ToolTurn.Summary("完成", 3, 2, 1, 2, 1, java.util.Map.of("a", new ToolTurn.Calls(2, 0)), 4, 27, 59, true), snapshot);
        turn.started("bb");
        assertEquals(1, snapshot.called());
        assertEquals(2, snapshot.attempts());
        assertEquals(2, turn.snapshot("完成").called());
        assertEquals(3, turn.snapshot("完成").attempts());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.calls().clear());
    }
    @Test void failedAttemptAndRetryDoNotCountChildCalls() {
        var turn = new ToolTurn(String::length);
        var callback = new ToolCallback() {
            boolean first = true;
            public ToolDefinition getToolDefinition() { return tool("demo").getToolDefinition(); }
            public String call(String input) {
                if (first) { first = false; throw new IllegalStateException("offline"); }
                return "done";
            }
        };
        turn.candidates(List.of(callback));
        var events = new io.github.javaside.springai.codetui.agent.tools.ToolEventCallback(callback, new StubListener());
        var main = new org.springframework.ai.chat.model.ToolContext(java.util.Map.of(ToolTurn.KEY, turn));
        assertThrows(IllegalStateException.class, () -> events.call("{}", main));
        assertEquals("done", events.call("{}", main));
        events.call("{}", new org.springframework.ai.chat.model.ToolContext(java.util.Map.of(ToolTurn.KEY, turn, "taskId", "child")));
        turn.candidates(List.of()); // L2 续跑后同名工具已经改为直接提供
        callback.first = true;
        assertThrows(IllegalStateException.class, () -> events.call("{}", main));
        assertEquals(new ToolTurn.Calls(2, 1), turn.snapshot("完成").calls().get("demo"));
    }
    @Test void tokenizationNeverHoldsSnapshotLock() {
        var ref = new java.util.concurrent.atomic.AtomicReference<ToolTurn>();
        var turn = new ToolTurn(s -> {
            assertFalse(Thread.holdsLock(ref.get()), "取消时读取快照不能排在分词之后");
            return s.length();
        });
        ref.set(turn);
        turn.candidates(List.of(tool("a")));
        turn.request(List.of(tool("toolSearchTool")));
        assertEquals(-13, turn.snapshot("取消").savedTokens());
    }
    @Test void resumeWithoutDiscoveryDropsOnlyCurrentCosts() throws Exception {
        var done = new CountDownLatch(1);
        var listener = new StubListener() {
            @Override public void onTurnComplete(long id) { done.countDown(); }
            Throwable failure;
            @Override public void onError(long id, Throwable error) { failure = error; done.countDown(); }
        };
        var model = new ChatModel() {
            int attempts;
            public ToolCallingChatOptions getOptions() { return ToolCallingChatOptions.builder().build(); }
            public ChatResponse call(Prompt prompt) { throw new AssertionError(); }
            public Flux<ChatResponse> stream(Prompt prompt) {
                var options = (ToolCallingChatOptions) prompt.getOptions();
                var turn = (ToolTurn) options.getToolContext().get(ToolTurn.KEY);
                // 模拟首次有发现 Advisor，续跑时没有候选、整个 Advisor 被跳过。
                if (++attempts == 1) {
                    turn.candidates(List.of(tool("a")));
                    turn.request(List.of());
                    return Flux.error(new StreamInterruptedException(1, new RuntimeException("中断")));
                }
                turn.request(List.of());
                return Flux.empty();
            }
        };
        var estimator = new TokenCountEstimator() {
            public int estimate(String text) { return text.length(); }
            public int estimate(MediaContent c) { return 0; }
            public int estimate(Iterable<MediaContent> c) { return 0; }
        };
        var sessions = DefaultSessionService.builder().sessionRepository(new RewritableInMemorySessionRepository()).build();
        var agent = new CodingAgent(ChatClient.create(model), listener, "s", new AtomicLong(), sessions, null, estimator);
        agent.submit("test");
        assertTrue(done.await(10, TimeUnit.SECONDS));
        if (listener.failure != null) fail(listener.failure);
        assertEquals(new ToolTurn.Summary("完成", 2, 1, 0, 0, 0, java.util.Map.of(), 0, 4, 0, true), agent.lastToolTurn());
    }

    @Test void switchDiscardsLateCancellationAndClearsPreviousFailure() throws Exception {
        var failed = new CountDownLatch(1);
        var listener = new StubListener() {
            @Override public void onError(long id, Throwable error) { failed.countDown(); }
        };
        var model = new ChatModel() {
            boolean first = true;
            public ChatResponse call(Prompt prompt) { throw new AssertionError(); }
            public Flux<ChatResponse> stream(Prompt prompt) {
                if (!first) return Flux.never();
                first = false;
                return Flux.error(new IllegalArgumentException("测试失败终态"));
            }
        };
        var agent = new CodingAgent(ChatClient.create(model), listener, "s", new AtomicLong(), null, null, null);
        agent.submit("fail");
        assertTrue(failed.await(5, TimeUnit.SECONDS));
        var previous = agent.lastToolTurn();
        assertEquals("失败", previous.outcome());
        var old = agent.submit("old");
        assertSame(previous, agent.lastToolTurn());
        agent.switchContext("new");
        assertNull(agent.lastToolTurn());
        agent.submit("new").dispose();
        var cancelled = agent.lastToolTurn();
        assertEquals("取消", cancelled.outcome());
        old.dispose();
        assertSame(cancelled, agent.lastToolTurn());
    }

    @Test void estimatorFailureIsNotReportedAsSavings() {
        var turn = new ToolTurn(s -> { throw new IllegalArgumentException(); });
        turn.candidates(List.of(tool("abc")));
        turn.started("ToolSearch");
        turn.found("[\"abc\"]");
        turn.request(List.of(tool("toolSearchTool"), tool("abc")));
        turn.started("abc");
        var stats = turn.snapshot("取消");
        assertFalse(stats.estimated());
        assertEquals(1, stats.pool());
        assertEquals(1, stats.loaded());
        assertEquals(1, stats.discovered());
        assertEquals(1, stats.called());
    }
}
