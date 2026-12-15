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
 * 示例 3：会话记忆——三步让 {@code ChatClient} 记住上下文。
 *
 * <p>大模型本身无状态，多轮对话要把历史一起发给它。会话（Session）替你存历史、发请求时自动拼上，只需要三步：
 * ① 建会话服务 ② 挂 advisor ③ 每次请求带会话 id。
 */
public class SessionMemoryDemo implements Demo {

    static final String SESSION_ID = "user-1";

    private final ChatClient chatClient;

    public SessionMemoryDemo(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    @Override
    public String title() {
        return "会话记忆：三步接入";
    }

    @Override
    public int order() {
        return 3;
    }

    /** 包级可见：测试要检查跑完后会话里存了什么。 */
    SessionService sessions;

    @Override
    public void run() {
        // ① 会话服务：会话存在这里。内存仓库，进程退出即丢（落库见 springai-boot-demo 示例 4）
        sessions = DefaultSessionService.builder()
                .sessionRepository(InMemorySessionRepository.builder().build())
                .build();
        // ② advisor：发请求前把历史拼进 prompt，收到回答后把问答存进会话
        List<Advisor> advisors = SessionAdvisors.builder(sessions).build();
        // ③ 会话 id：同一个 id 就是同一段记忆；不同用户用不同 id
        String sessionId = SESSION_ID;

        String question1 = "我最喜欢的编程语言是 Java，请记住。";
        System.out.println("问：" + question1 + "\n答：" + ask(advisors, sessionId, question1) + "\n");

        String question2 = "我刚才说我最喜欢的编程语言是什么？";
        System.out.println("问：" + question2 + "\n答：" + ask(advisors, sessionId, question2) + "\n");

        // 会话里存了什么：一问一答各是一条事件（事件 = 一条消息 + id + 时间戳）
        sessions.getEvents(sessionId, EventFilter.all())
                .forEach(e -> System.out.println("  " + e.getMessageType() + "  " + e.getMessage().getText()));
    }

    /** 每个请求都要带这两样：advisor 和会话 id。 */
    private String ask(List<Advisor> advisors, String sessionId, String question) {
        return chatClient.prompt().user(question)
                .advisors(advisors)
                .advisors(SessionAdvisors.session(sessionId))
                .call().content();
    }

}
