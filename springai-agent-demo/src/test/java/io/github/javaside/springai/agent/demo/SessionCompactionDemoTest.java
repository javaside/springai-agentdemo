package io.github.javaside.springai.agent.demo;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 5 课「自动压缩」的行为，不需要 API key：连聊 5 轮，第 4 轮后视图超过 3 个回合触发压缩——
 * 日志只多一条边界、旧事件原样不动；可见部分缩回最近 2 个回合，第 5 轮模型只拿到 4 条历史。
 */
class SessionCompactionDemoTest {

    @Test
    void logKeepsGrowingWhileTheVisiblePartShrinksAfterCompaction() {
        ScriptedChatModel model = new ScriptedChatModel(p -> ScriptedChatModel.text("回声：" + ScriptedChatModel.lastUserText(p)));
        SessionCompactionDemo demo = new SessionCompactionDemo(ChatClient.builder(model).build());

        demo.run();

        List<SessionEvent> log = demo.sessions.getEvents(SessionCompactionDemo.SESSION_ID, EventFilter.all());
        List<SessionEvent> visible = demo.sessions.getEvents(SessionCompactionDemo.SESSION_ID, EventFilter.active());
        assertEquals(List.of(MessageType.USER, MessageType.ASSISTANT, MessageType.USER, MessageType.ASSISTANT,
                MessageType.USER, MessageType.ASSISTANT, MessageType.USER, MessageType.ASSISTANT),
                log.subList(0, 8).stream().map(SessionEvent::getMessageType).toList());   // 前 4 轮原样在日志里
        assertEquals(EventType.COMPACTION, log.get(8).getType());                           // 第 9 条：第 4 轮后的压缩边界
        assertFalse(log.get(8).hasMessage());
        assertEquals(11, log.size());                                                        // 10 条问答 + 1 条边界
        assertEquals(6, visible.size());                                                     // 最近 2 个回合 + 第 5 轮
        assertTrue(visible.stream().allMatch(SessionEvent::hasMessage));                     // 边界本身不进可见部分
        assertEquals(List.of(1, 3, 5, 7, 5), model.promptSizes());                           // 第 5 轮只带 4 条历史
    }
}
