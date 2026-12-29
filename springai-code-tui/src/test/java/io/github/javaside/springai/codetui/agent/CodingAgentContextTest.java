package io.github.javaside.springai.codetui.agent;

import io.github.javaside.springai.codetui.agent.session.ContextStats;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.content.MediaContent;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.compaction.CompactionResult;
import org.springframework.ai.session.compaction.CompactionStrategy;
import org.springframework.ai.session.compaction.CompactionTrigger;
import org.springframework.ai.tokenizer.TokenCountEstimator;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * CodingAgent.contextStats：读会话事件（按消息类型分桶、计数）+ 拼接消息文本估算 token，
 * 组成纯 Java 的 {@link ContextStats}。策略数（阈值/窗口/保留窗口）取自 {@link AgentTools} 同包常量。
 * 不涉及 ChatClient / listener / 压缩策略——故这几项传 null。
 */
class CodingAgentContextTest {
    @Test
    void estimatesBuiltinsWithoutMcp() {
        var agent = agentOver(null, LEN_ESTIMATOR);
        agent.bindBuiltinTools(List.of(new org.springframework.ai.tool.ToolCallback() {
            public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
                return org.springframework.ai.tool.definition.DefaultToolDefinition.builder()
                        .name("read").description("file").inputSchema("{}").build();
            }
            public String call(String input) { throw new AssertionError(); }
        }));
        assertEquals(List.of(new io.github.javaside.springai.codetui.agent.session.ToolCost("内置", 1, 10)),
                agent.toolCosts());
    }

    /** 只回放预置事件/消息的假 SessionService；其余方法用不到，抛未支持。 */
    private static final class StubSessionService implements SessionService {
        final List<SessionEvent> events;
        final List<Message> messages;
        StubSessionService(List<SessionEvent> events, List<Message> messages) {
            this.events = events; this.messages = messages;
        }
        @Override public List<SessionEvent> getEvents(String id, EventFilter f) { return events; }
        @Override public List<Message> getMessages(String id) { return messages; }
        @Override public Session create(CreateSessionRequest r) { throw new UnsupportedOperationException(); }
        @Override public Session findById(String id) { throw new UnsupportedOperationException(); }
        // 官方 2.1.0：findByUserId 并入 findByMetadata；appendEvents/getEventVersion 为新抽象方法，本桩用不到，给最小实现
        @Override public List<Session> findByMetadata(String name, String value) { throw new UnsupportedOperationException(); }
        @Override public void delete(String id) { throw new UnsupportedOperationException(); }
        @Override public int deleteExpiredSessions(Instant i) { throw new UnsupportedOperationException(); }
        @Override public void appendEvent(SessionEvent e) { throw new UnsupportedOperationException(); }
        @Override public boolean appendEvents(String id, List<SessionEvent> events, long expectedVersion) { throw new UnsupportedOperationException(); }
        @Override public long getEventVersion(String id) { return 0L; }
        @Override public CompactionResult compact(String id, CompactionTrigger t, CompactionStrategy s) {
            throw new UnsupportedOperationException();
        }
    }

    /** 确定性估算器：token 数 = 文本字符数（便于精确断言）。 */
    private static final TokenCountEstimator LEN_ESTIMATOR = new TokenCountEstimator() {
        @Override public int estimate(String text) { return text.length(); }
        @Override public int estimate(MediaContent c) { return 0; }
        @Override public int estimate(Iterable<MediaContent> c) { return 0; }
    };

    private static SessionEvent event(Message m) {
        return SessionEvent.builder().sessionId("s").message(m).build();
    }

    private static CodingAgent agentOver(SessionService svc, TokenCountEstimator est) {
        // contextStats 只依赖 sessionService + estimator；chatClient/listener/manualStrategy 用不到。
        return new CodingAgent(null, null, "s", new AtomicLong(), svc, null, est);
    }

    @Test
    void contextStats_toolResponseMessage_responseDataIsIncludedInTokenEstimate() {
        // ToolResponseMessage.getText() 在 Spring AI 2.0 里始终返回 ""（父类构造传空串），
        // 工具输出的实际内容只在 getResponses()[i].responseData() 里。
        // 未修复时这1MB 的工具输出完全漏算，/context 面板显示几乎为 0。
        String bigOutput = "x".repeat(100_000);   // 模拟大型 BashOutput
        ToolResponseMessage toolMsg = ToolResponseMessage.builder()
                .responses(List.of(new ToolResponse("call-1", "Bash", bigOutput)))
                .build();
        List<SessionEvent> events = List.of(
                event(new UserMessage("run it")),
                event(toolMsg));
        List<Message> messages = List.of(new UserMessage("run it"), toolMsg);

        CodingAgent agent = agentOver(new StubSessionService(events, messages), LEN_ESTIMATOR);
        ContextStats s = agent.contextStats();

        assertEquals(2, s.events());
        assertEquals(1, s.userEvents());
        assertEquals(1, s.toolEvents());
        // LEN_ESTIMATOR 直接返回字符数；"run it\n" + bigOutput + "\n"
        long expected = "run it\n".length() + bigOutput.length() + 1L;
        assertEquals(expected, s.estimatedTokens(),
                "ToolResponseMessage.responseData 必须计入 token 估算，不能因 getText()==\"\" 漏算");
    }

    @Test
    void contextStats_countsEventsByType_andEstimatesTokensFromMessageText() {
        List<SessionEvent> events = List.of(
                event(new UserMessage("hello")),
                event(new AssistantMessage("world!!")),
                event(new AssistantMessage("again")));
        // 官方 2.1.0：/context 读活跃视图，事件与消息同源（桩 getEvents(id, filter) 恒返同一列表）。
        // 拼接文本 = "hello\n" + "world!!\n" + "again\n"（各 +1 换行）；LEN_ESTIMATOR 直接返回长度。
        CodingAgent agent = agentOver(new StubSessionService(events, null), LEN_ESTIMATOR);

        ContextStats s = agent.contextStats();

        assertEquals(3, s.events(), "事件总数");
        assertEquals(1, s.userEvents(), "用户事件数");
        assertEquals(2, s.assistantEvents(), "助手事件数");
        assertEquals(0, s.toolEvents(), "工具事件数");
        assertEquals(0, s.otherEvents(), "其他事件数");
        assertEquals(("hello\n" + "world!!\n" + "again\n").length(), s.estimatedTokens(), "估算 token = 拼接文本长度");
        // 策略数直接映射自 AgentTools 常量（同包可见），保证 /context 展示与实际装配一致。
        assertEquals(AgentTools.autoCompactionThreshold(null), s.tokenThreshold());
        assertEquals(AgentTools.CONTEXT_WINDOW_TOKENS, s.contextWindow());
        assertEquals(AgentTools.MAX_EVENTS_TO_KEEP, s.autoKeepEvents());
        assertEquals(AgentTools.MANUAL_MAX_EVENTS_TO_KEEP, s.manualKeepEvents());
    }

    @Test
    void contextStats_emptySession_isAllZeroCountsAndZeroTokens() {
        CodingAgent agent = agentOver(new StubSessionService(List.of(), List.of()), LEN_ESTIMATOR);

        ContextStats s = agent.contextStats();

        assertEquals(0, s.events(), "空会话事件数为 0");
        assertEquals(0, s.estimatedTokens(), "空会话不调用估算器，token 为 0");
    }
}
