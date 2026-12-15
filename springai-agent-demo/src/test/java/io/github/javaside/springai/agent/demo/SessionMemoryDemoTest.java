package io.github.javaside.springai.agent.demo;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.SessionEvent;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 3 课「三步接入」的行为，不需要 API key（模型用 {@link ScriptedChatModel} 回声）：
 * 跑完 {@code run()} 后会话里有 4 条事件、第 2 轮 prompt 带上了前一轮的历史；系统提示词每次都发给模型，但不进会话。
 */
class SessionMemoryDemoTest {

    static ScriptedChatModel echo() {
        return new ScriptedChatModel(p -> ScriptedChatModel.text("回声：" + ScriptedChatModel.lastUserText(p)));
    }

    @Test
    void twoTurnsStoreFourEventsAndSecondPromptCarriesTheHistory() {
        ScriptedChatModel model = echo();
        SessionMemoryDemo demo = new SessionMemoryDemo(ChatClient.builder(model).build());

        demo.run();

        assertEquals(List.of(MessageType.USER, MessageType.ASSISTANT, MessageType.USER, MessageType.ASSISTANT),
                demo.sessions.getEvents(SessionMemoryDemo.SESSION_ID, EventFilter.all())
                        .stream().map(SessionEvent::getMessageType).toList());
        assertEquals(List.of(1, 3), model.promptSizes());
    }

    @Test
    void systemPromptIsSentOnEveryRequestButNeverStored() {
        ScriptedChatModel model = echo();
        SessionMemoryDemo demo = new SessionMemoryDemo(
                ChatClient.builder(model).defaultSystem("你是一个中文 AI 助手。").build());

        demo.run();

        // 每次请求模型都收到系统消息且在最前；日志里却一条 SYSTEM 事件都没有
        assertEquals(List.of(List.of("SYSTEM", "USER"), List.of("SYSTEM", "USER", "ASSISTANT", "USER")),
                model.promptTypeSequences());
        assertTrue(demo.sessions.getEvents(SessionMemoryDemo.SESSION_ID, EventFilter.all())
                .stream().noneMatch(e -> e.getMessageType() == MessageType.SYSTEM));
    }
}
