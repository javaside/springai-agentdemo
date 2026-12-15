package io.github.javaside.springai.agent.demo;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.SessionEvent;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 第 7 课（进阶）的行为，不调模型：直接用 {@code SessionService} 追加的 4 条事件（2 条消息 + 2 条自定义进度事件）
 * 全在日志里；按类型能只读进度事件；自定义事件不进可见部分。同一个示例重复运行不撞会话 id。
 */
class SessionBasicsDemoTest {

    @Test
    void logHoldsMessagesAndCustomEventsWhileTheViewHoldsOnlyMessages() {
        SessionBasicsDemo demo = new SessionBasicsDemo();
        demo.run();

        List<SessionEvent> log = demo.sessions.getEvents(SessionBasicsDemo.SESSION_ID, EventFilter.all());
        assertEquals(List.of("MESSAGE", "DEMO.PROGRESS", "MESSAGE", "DEMO.PROGRESS"),
                log.stream().map(e -> e.getType().toString()).toList());
        List<SessionEvent> progress = demo.sessions.getEvents(SessionBasicsDemo.SESSION_ID,
                EventFilter.builder().eventTypes(Set.of(SessionBasicsDemo.PROGRESS)).build());
        assertEquals(2, progress.size());
        assertEquals("research", progress.get(0).getPayload().get("step"));
        assertEquals(20, progress.get(0).getPayload().get("percent"));
        assertEquals("done", progress.get(1).getPayload().get("step"));
        assertEquals(100, progress.get(1).getPayload().get("percent"));
        assertEquals(List.of(MessageType.USER, MessageType.ASSISTANT),                      // 自定义事件不进可见部分
                demo.sessions.getEvents(SessionBasicsDemo.SESSION_ID, EventFilter.active())
                        .stream().map(SessionEvent::getMessageType).toList());
    }

    @Test
    void runningTwiceDoesNotCollideOnTheSessionId() {
        SessionBasicsDemo demo = new SessionBasicsDemo();
        demo.run();
        assertDoesNotThrow(demo::run);        // 每次 run() 新建会话服务：菜单里重复运行不会撞 id
    }
}
