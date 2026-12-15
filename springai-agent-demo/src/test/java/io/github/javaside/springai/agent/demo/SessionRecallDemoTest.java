package io.github.javaside.springai.agent.demo;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.session.tool.SessionRecallTools;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 6 课「找回被压缩的内容」的行为，不需要 API key：4 轮 + 压缩后暗号离开可见范围，第 5 轮模型调用
 * {@code conversation_search} 从整份日志里把它搜回来并作答；旧事件没有回到可见范围。
 */
class SessionRecallDemoTest {

    /** 任意一个会话服务即可：拼工具入参只需要工具的 schema。 */
    static SessionService anySessions() {
        return DefaultSessionService.builder().sessionRepository(InMemorySessionRepository.builder().build()).build();
    }

    /** 问「暗号是什么」就请求搜索工具；拿到工具结果后把它原样说出来。 */
    static ScriptedChatModel recallModel(SessionService any) {
        return new ScriptedChatModel(p -> ScriptedChatModel.isToolResult(p)
                ? ScriptedChatModel.text("你最早说的是：" + ScriptedChatModel.firstToolResult(p))
                : ScriptedChatModel.lastUserText(p).contains("暗号是什么")
                        ? ScriptedChatModel.toolCall("conversation_search", recallArguments(any, "海棠"))
                        : ScriptedChatModel.text("回声：" + ScriptedChatModel.lastUserText(p)));
    }

    @Test
    void modelSearchesTheWholeLogAndAnswersFromOutsideTheVisiblePart() {
        ScriptedChatModel model = recallModel(anySessions());
        SessionRecallDemo demo = new SessionRecallDemo(ChatClient.builder(model).build());

        demo.run();

        List<SessionEvent> log = demo.sessions.getEvents(SessionRecallDemo.SESSION_ID, EventFilter.all());
        List<String> visible = ids(demo.sessions.getEvents(SessionRecallDemo.SESSION_ID, EventFilter.active()));
        assertEquals(13, log.size());                                                   // 4 轮 8 条 + 边界 + 第 5 轮 4 条
        assertEquals(8, visible.size());
        assertTrue(log.get(10).hasToolCalls());                                          // 第 11 条：模型请求调用搜索工具
        assertEquals("conversation_search",
                ((AssistantMessage) log.get(10).getMessage()).getToolCalls().get(0).name());
        assertFalse(visible.contains(log.get(0).getId()));                               // 暗号那一轮仍不可见
        assertEquals(List.of(1, 3, 5, 7, 5, 7), model.promptSizes());
    }

    @Test
    void withoutSessionIdInToolContextTheToolCallFails() {
        // 负向：不带 .sessionIdInToolContext(true)，模型调用搜索工具时拿不到会话 id
        SessionService sessions = anySessions();
        sessions.create(CreateSessionRequest.builder().id("neg").build());
        List<Advisor> advisors = SessionAdvisors.builder(sessions).build();          // 注意：没有 sessionIdInToolContext(true)
        ChatClient client = ChatClient.builder(recallModel(sessions)).build();

        // 实测（2026-12-15 探针）：IllegalArgumentException: ToolContext is required by the method as an argument
        Exception ex = assertThrows(IllegalArgumentException.class, () -> client.prompt().user("暗号是什么")
                .advisors(advisors).advisors(SessionAdvisors.session("neg"))
                .tools(SessionRecallTools.builder(sessions).build()).call().content());
        assertTrue(ex.getMessage().contains("ToolContext is required"), ex.getMessage());
    }

    @Test
    void recallArgumentsTargetTheKeywordParameter() {
        SessionService sessions = anySessions();
        ToolCallback recall = recallTool(sessions);

        String result = recall.call(recallArguments(sessions, "海棠"),
                new ToolContext(Map.of(SessionRecallTools.SESSION_ID_CONTEXT_KEY, "no-such-session")));

        // 关键词落在了正确的形参上：工具正常执行并返回「没搜到」，而不是一句「缺关键词」的错误提示。
        // 返回值落盘时是 JSON 字符串字面量，所以带一对引号
        assertEquals("\"No results found.\"", result);
    }

    static ToolCallback recallTool(SessionService sessions) {
        return ToolCallbacks.from(SessionRecallTools.builder(sessions).build())[0];
    }

    /**
     * 按输入 schema 里的属性名拼会话搜索工具的入参（关键词是第一个形参）。本仓库编译没开 {@code -parameters}，
     * Spring 7 也不再从 LocalVariableTable 取形参名，所以 {@code @Tool} 形参在 schema 里叫 {@code arg0}：
     * 写成 {@code {"query":..}} 时关键词为空，工具只会返回一句错误提示，模型答不出暗号。
     */
    static String recallArguments(SessionService sessions, String keyword) {
        String schema = recallTool(sessions).getToolDefinition().inputSchema();
        String property = new ObjectMapper().readTree(schema).get("properties").propertyNames().iterator().next();
        return "{\"" + property + "\":\"" + keyword + "\"}";
    }

    static List<String> ids(List<SessionEvent> events) {
        return events.stream().map(SessionEvent::getId).toList();
    }
}
