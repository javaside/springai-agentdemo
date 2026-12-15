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
import org.springframework.ai.session.tool.SessionRecallTools;

import java.util.List;

/**
 * 示例 6：会话召回——找回被压缩的内容。
 *
 * <p>被压缩掉的内容还在会话里，只是不在模型的可见范围。Spring AI 自带一个会话搜索工具（{@code conversation_search}）：
 * 注册给模型，它就能按关键词搜整份会话，把旧内容找回来。
 */
public class SessionRecallDemo implements Demo {

    static final String SESSION_ID = "user-1";

    private final ChatClient chatClient;

    public SessionRecallDemo(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    @Override
    public String title() {
        return "会话召回：找回被压缩的内容";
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
                // 压缩配置同第 5 课
                .compaction(new TurnCountTrigger(3), WindowCompactionStrategy.builder().lastTurns(2).build())
                // 比第 5 课只多这一行：把会话 id 放进工具上下文，搜索工具才知道该搜哪个会话
                .sessionIdInToolContext(true)
                .build();
        String sessionId = SESSION_ID;

        // 第 1 轮记住暗号，再聊 3 轮闲话；第 4 轮后触发压缩，暗号离开模型可见范围
        ask(advisors, sessionId, "请记住：我的项目暗号是『海棠』。");
        for (String chat : List.of("今天天气不错。", "我中午吃了一碗面。", "下午还有一个会要开。")) {
            ask(advisors, sessionId, chat);
        }
        System.out.println("第 4 轮后：会话里 " + sessions.getEvents(sessionId, EventFilter.all()).size()
                + " 条，模型可见 " + sessions.getEvents(sessionId, EventFilter.active()).size() + " 条——暗号已不在可见范围。\n");

        // 第 5 轮：只多一个 .tools(..)，把会话搜索工具注册给模型
        String question = "我最早告诉你的项目暗号是什么？（看不到的话用会话搜索工具查）";
        String answer = chatClient.prompt().user(question)
                .advisors(advisors)
                .advisors(SessionAdvisors.session(sessionId))
                .tools(SessionRecallTools.builder(sessions).build())
                .call().content();
        System.out.println("问：" + question + "\n答：" + answer + "\n");

        // 搜回来的是一段摘录，只进这一轮的 prompt；暗号那一轮并没有回到模型可见范围
        System.out.println("第 5 轮后：会话里 " + sessions.getEvents(sessionId, EventFilter.all()).size()
                + " 条，模型可见 " + sessions.getEvents(sessionId, EventFilter.active()).size()
                + " 条——暗号是搜索工具从会话里找回来的，旧内容并没有回到可见范围。");
    }

    /** 同第 3 课：每个请求都要带 advisor 和会话 id。 */
    private String ask(List<Advisor> advisors, String sessionId, String question) {
        return chatClient.prompt().user(question)
                .advisors(advisors)
                .advisors(SessionAdvisors.session(sessionId))
                .call().content();
    }

}
