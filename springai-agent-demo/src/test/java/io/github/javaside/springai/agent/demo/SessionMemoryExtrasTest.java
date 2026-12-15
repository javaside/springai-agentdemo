package io.github.javaside.springai.agent.demo;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.session.compaction.ChatModelSummarizer;
import org.springframework.ai.session.compaction.TurnCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * README 第 5 课「延伸：配摘要器」那段代码的依据。
 *
 * <p>钉的是 Spring AI 自身的行为，本仓库没有对应的实现；断言是否有效靠变异确认
 * （改掉配置里的一个数字，断言必须变红）。
 */
class SessionMemoryExtrasTest {

    static final String SID = "extras";

    @Test
    void summaryCompactionKeepsSyntheticSummaryTurnInView() {
        SessionService sessions = DefaultSessionService.builder()
                .sessionRepository(InMemorySessionRepository.builder().build())
                .build();
        ScriptedChatModel summarizer = new ScriptedChatModel(p -> ScriptedChatModel.text("【摘要】前两轮。"));
        List<Advisor> advisors = SessionAdvisors.builder(sessions)
                .compaction(new TurnCountTrigger(2), WindowCompactionStrategy.builder().lastTurns(1)
                        .summarizer(ChatModelSummarizer.builder(summarizer).build()).build())
                .build();
        ScriptedChatModel model = new ScriptedChatModel(p -> ScriptedChatModel.text("回声：" + ScriptedChatModel.lastUserText(p)));
        ChatClient client = ChatClient.builder(model).build();
        for (int i = 1; i <= 3; i++) {
            client.prompt().user("第" + i + "句").advisors(advisors).advisors(SessionAdvisors.session(SID)).call().content();
        }

        List<SessionEvent> log = sessions.getEvents(SID, EventFilter.all());
        assertEquals(9, log.size());
        assertEquals(EventType.COMPACTION, log.get(6).getType());
        assertTrue(log.get(7).isSynthetic() && log.get(8).isSynthetic());
        assertTrue(log.get(7).isTurnStart());
        assertEquals(MessageType.USER, log.get(7).getMessageType());
        assertEquals(MessageType.ASSISTANT, log.get(8).getMessageType());
        assertEquals("【摘要】前两轮。", log.get(8).getMessage().getText());
        assertEquals(List.of(log.get(7).getId(), log.get(8).getId(), log.get(4).getId(), log.get(5).getId()),
                ids(sessions.getEvents(SID, EventFilter.active())));   // 摘要回合在前，保留回合在后
        assertEquals(List.of(1, 3, 5), model.promptSizes());
        assertEquals(List.of(2), summarizer.promptSizes());
    }

    static List<String> ids(List<SessionEvent> events) {
        return events.stream().map(SessionEvent::getId).toList();
    }
}
