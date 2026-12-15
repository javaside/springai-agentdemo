package io.github.javaside.springai.agent.demo;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.session.compaction.TurnCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;

import java.util.List;

/**
 * 示例 5：会话压缩——自动缩小上下文。
 *
 * <p>上下文快撑爆时，让旧的回合自动离开模型的视野：模型可见的回合数超过阈值就压缩，压缩后只留最近几个回合。
 * 旧内容并没有删，仍在会话里（示例 6 能找回来）。
 */
public class SessionCompactionDemo implements Demo {

    static final String SESSION_ID = "user-1";

    /** 每轮请模型记住的一件事：句子短，模型答得也短，条数看得清。 */
    private static final String[] FACTS = { "我住在杭州。", "我养了一只猫，叫团子。", "我周末喜欢爬山。",
            "我最近在学 Rust。", "我最喜欢的编程语言是 Java。" };

    private final ChatClient chatClient;

    public SessionCompactionDemo(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    @Override
    public String title() {
        return "会话压缩：自动缩小上下文";
    }

    @Override
    public int order() {
        return 6;
    }

    /** 包级可见：测试要检查跑完后会话里存了什么。 */
    SessionService sessions;

    @Override
    public void run() {
        sessions = DefaultSessionService.builder()
                .sessionRepository(InMemorySessionRepository.builder().build())
                .build();
        List<Advisor> advisors = SessionAdvisors.builder(sessions)
                // 比第 3 课只多这两行：模型可见的回合超过 3 个就压缩，压缩后只留最近 2 个回合（演示用小数字）
                .compaction(new TurnCountTrigger(3), WindowCompactionStrategy.builder().lastTurns(2).build())
                .build();
        String sessionId = SESSION_ID;

        // 每轮结束看一眼：会话里存了几条、模型能看到几条（EventFilter.active() 就是下次请求会带给模型的历史）
        for (int i = 0; i < FACTS.length; i++) {
            ask(advisors, sessionId, "请记住：" + FACTS[i]);
            System.out.println("第 " + (i + 1) + " 轮后：会话里 " + sessions.getEvents(sessionId, EventFilter.all()).size()
                    + " 条，模型可见 " + sessions.getEvents(sessionId, EventFilter.active()).size() + " 条");
        }

        System.out.println("\n压缩后模型能看到的历史：");
        sessions.getEvents(sessionId, EventFilter.active())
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
