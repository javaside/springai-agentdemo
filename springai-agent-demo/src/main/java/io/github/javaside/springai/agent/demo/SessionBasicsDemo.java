package io.github.javaside.springai.agent.demo;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;

import java.util.Set;

/**
 * 示例 7（进阶）：直接用 SessionService——前四课的存与读都是 advisor 代劳的，这一课不调模型，自己动手做一遍。
 *
 * <p>三步：① 建会话 ② 往里追加事件（一条消息就是一个事件；也可以追加自己类型的事件，数据放 payload）
 * ③ 读回来（整份日志，或只要某一种事件）。
 */
public class SessionBasicsDemo implements Demo {

    static final String SESSION_ID = "order-1001";

    /** 自己的事件类型：名字要大写，带自己的前缀免得和框架将来的类型撞名。 */
    static final EventType PROGRESS = EventType.of("DEMO.PROGRESS");

    @Override
    public String title() {
        return "进阶：直接用 SessionService（不调模型）";
    }

    @Override
    public int order() {
        return 7;
    }

    /** 包级可见：测试要检查跑完后会话里存了什么。 */
    SessionService sessions;

    @Override
    public void run() {
        sessions = DefaultSessionService.builder()
                .sessionRepository(InMemorySessionRepository.builder().build())
                .build();
        String sessionId = SESSION_ID;

        // ① 建会话（第 3 课里是 advisor 替你做的）
        sessions.create(CreateSessionRequest.builder().id(sessionId).build());
        // ② 追加事件：一条消息就是一个事件；也可以追加自己类型的事件，数据放 payload
        sessions.appendMessage(sessionId, UserMessage.builder().text("帮我查一下明天的天气。").build());
        sessions.appendEvent(SessionEvent.builder().sessionId(sessionId).type(PROGRESS)
                .payload("step", "research").payload("percent", 20).build());
        sessions.appendMessage(sessionId, AssistantMessage.builder().content("明天晴，26℃。").build());
        sessions.appendEvent(SessionEvent.builder().sessionId(sessionId).type(PROGRESS)
                .payload("step", "done").payload("percent", 100).build());

        // ③ 读回来：整份日志
        System.out.println("会话 " + sessionId + " 的全部事件：");
        for (SessionEvent e : sessions.getEvents(sessionId, EventFilter.all())) {
            System.out.println("  " + (e.hasMessage() ? e.getMessageType() + "  " + e.getMessage().getText()
                    : e.getType() + "  " + e.getPayload()));
        }
        // 只要某一种事件：自己类型的事件不进 prompt，要用 eventTypes 从整份日志里读；
        // 想知道「现在进行到哪了」就取最后一条——日志只追加，要改状态就再追加一条
        System.out.println("\n只看进度事件：");
        sessions.getEvents(sessionId, EventFilter.builder().eventTypes(Set.of(PROGRESS)).build())
                .forEach(e -> System.out.println("  " + e.getPayload()));
    }

}
