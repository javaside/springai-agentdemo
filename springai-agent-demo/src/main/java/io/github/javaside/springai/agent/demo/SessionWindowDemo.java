package io.github.javaside.springai.agent.demo;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;

import java.util.List;

/**
 * 示例 4：会话记忆——只带最近 N 条。
 *
 * <p>聊久了历史越来越长，每次请求的 token 也越来越多。在第 3 课的基础上多一行配置：让模型每次只带最近 N 条历史。
 * 历史一条不丢，全在会话里；只是不再全部塞进 prompt。
 */
public class SessionWindowDemo implements Demo {

    static final String SESSION_ID = "user-1";

    private final ChatClient chatClient;

    public SessionWindowDemo(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    @Override
    public String title() {
        return "会话记忆：只带最近 N 条";
    }

    @Override
    public int order() {
        return 4;
    }

    /** 包级可见：测试要检查跑完后会话里存了什么。 */
    SessionService sessions;

    @Override
    public void run() {
        sessions = DefaultSessionService.builder()
                .sessionRepository(InMemorySessionRepository.builder().build())
                .build();
        // 比第 3 课只多这两行：每次请求只带最近 4 条历史（演示用小数字，实际按 token 预算调大）
        EventFilter last4 = EventFilter.active().toBuilder().lastN(4).build();
        List<Advisor> advisors = SessionAdvisors.builder(sessions)
                .memory(memory -> memory.eventFilter(last4))
                .build();
        String sessionId = SESSION_ID;

        // 连聊 5 轮，每轮提问前看一眼：advisor 马上要带给模型的历史有几条
        for (int i = 1; i <= 5; i++) {
            System.out.println("第 " + i + " 轮  模型拿到历史 " + sessions.getEvents(sessionId, last4).size() + " 条");
            System.out.println("        答：" + ask(advisors, sessionId, "请记住：这是第 " + i + " 件事。"));
        }

        System.out.println("\n会话里的全部事件（" + sessions.getEvents(sessionId, EventFilter.all()).size() + " 条，一条没丢）：");
        sessions.getEvents(sessionId, EventFilter.all())
                .forEach(e -> System.out.println("  " + e.getMessageType() + "  " + e.getMessage().getText()));
    }

    /** 同第 3 课：每个请求都要带 advisor 和会话 id。 */
    private String ask(List<Advisor> advisors, String sessionId, String question) {
        return chatClient.prompt().user(question)
                .advisors(advisors)
                .advisors(SessionAdvisors.session(sessionId))
                .call().content();
    }

}
