package io.github.javaside.springai.agent.demo;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 4 课「只带最近 N 条」的行为，不需要 API key：连聊 5 轮，日志 10 条一条没丢、没有压缩；
 * 第 3 轮起模型每次只拿到 4 条历史（prompt 里 5 条 = 4 条历史 + 新提问）。
 */
class SessionWindowDemoTest {

    @Test
    void promptIsCappedAtTheWindowWhileTheLogKeepsEverything() {
        ScriptedChatModel model = new ScriptedChatModel(p -> ScriptedChatModel.text("回声：" + ScriptedChatModel.lastUserText(p)));
        SessionWindowDemo demo = new SessionWindowDemo(ChatClient.builder(model).build());

        demo.run();

        List<SessionEvent> log = demo.sessions.getEvents(SessionWindowDemo.SESSION_ID, EventFilter.all());
        assertEquals(10, log.size());                                                     // 5 轮一问一答，一条没丢
        assertTrue(log.stream().noneMatch(e -> e.getType().equals(EventType.COMPACTION))); // 只开窗口，没压缩
        assertEquals(List.of(1, 3, 5, 5, 5), model.promptSizes());                        // 第 3 轮起只带 4 条历史
    }
}
