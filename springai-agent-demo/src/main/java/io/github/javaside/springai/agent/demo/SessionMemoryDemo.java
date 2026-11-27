package io.github.javaside.springai.agent.demo;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;

import java.time.ZoneId;
import java.util.List;

/**
 * 示例 5：会话记忆（Session Memory）—— 把会话接进 ChatClient。
 *
 * <p>示例 3 手工做的事——往会话里 {@code appendMessage}、读视图——在真实对话里由谁做？答案是 {@link SessionAdvisors}
 * 建好的两个 advisor，它们把 {@code ChatClient} 变成一个<b>无状态</b>的「驾驭者」（harness）：会话是状态，跑在会话上的
 * 不是。两个 advisor 各管一段：
 * <ul>
 *   <li>{@code SessionMemoryAdvisor}：每次模型调用都经过它——按会话 id 找 / 建会话，读视图拼进 prompt，
 *       存下本次的用户消息（或工具结果），模型回答后再存回复；</li>
 *   <li>{@code SessionTurnAdvisor}：每次 {@code ChatClient} 调用经过它一次（包住整个回合，含工具循环）——
 *       建会话、回合结束后触发压缩（本示例先不配，示例 6 再配）。</li>
 * </ul>
 * 所以 {@code ChatClient} 自己什么都不记：同一个实例可以跑任何会话的任何一轮，历史全在会话里。
 *
 * <p>和示例 2（ChatMemory，已弃用）对照：ChatMemory 是「每个会话一个 {@code List<Message>}，窗口一淘汰就没了」；
 * Session 是「每个会话一个 {@code List<SessionEvent>}，每条带 id / 时间 / 类型，只会追加」。两边用同一个两轮场景。
 *
 * <p>跑完记得住的一句话：<b>两个 advisor 替你做了示例 3 里手写的 append / read：每次请求把日志的视图拼进 prompt，
 * 再把新的问与答追加进日志；系统提示词不进会话。</b>
 *
 * <p>官方文档：<a href="https://docs.spring.io/spring-ai/reference/api/session/chat-client.html">Session Memory → ChatClient Integration</a>。
 */
public class SessionMemoryDemo implements Demo {

    static final String FIRST_QUESTION = "我最喜欢的编程语言是 Java，请记住。";

    static final String SECOND_QUESTION = "我刚才说我最喜欢的编程语言是什么？";

    private final ChatClient chatClient;

    public SessionMemoryDemo(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    @Override
    public String title() {
        return "会话记忆：接入 ChatClient（SessionAdvisors）";
    }

    @Override
    public int order() {
        return 5;
    }

    @Override
    public void run() {
        String sessionId = "user-1";
        ZoneId zone = ZoneId.systemDefault();

        TwoTurnRun run = runTwoTurns(this.chatClient, SessionDemoSupport.newSessions(), sessionId);

        System.out.println("第1轮 问：" + FIRST_QUESTION);
        System.out.println("第1轮 答：" + run.firstAnswer() + "\n");

        System.out.println("第 2 轮请求会带上这段历史（" + run.historyBeforeSecondTurn().size()
                + " 条，模型看到的就是它们）：");
        printEvents(run.historyBeforeSecondTurn(), zone);
        System.out.println();

        System.out.println("第2轮 问：" + SECOND_QUESTION);
        System.out.println("第2轮 答：" + run.secondAnswer() + "\n");

        System.out.println("会话 " + sessionId + " 的事件日志（" + run.log().size() + " 条，只追加、不修改）：");
        printEvents(run.log(), zone);
        System.out.println("每条事件自带：id（UUID，上面显示前 8 位）、所属会话、时间戳、事件类型（MESSAGE）、"
                + "消息类型（user / assistant / tool）");
        System.out.println("注意：共享 ChatClient 配了 defaultSystem，模型每次请求都收到系统提示词，但日志里没有 system 事件——"
                + "系统提示词是配置，每次从代码给，不进会话（示例 3 试过直接存会被拒绝）。");
    }

    private static void printEvents(List<SessionEvent> events, ZoneId zone) {
        for (int i = 0; i < events.size(); i++) {
            System.out.println("  " + SessionDemoSupport.describeEvent(i + 1, events.get(i), zone));
        }
    }

    /** 跑同一个会话上的两轮对话，返回两轮的回答、第 2 轮发出前的活跃视图、两轮后的整份日志。 */
    static TwoTurnRun runTwoTurns(ChatClient chatClient, SessionService sessions, String sessionId) {
        List<Advisor> sessionAdvisors = SessionAdvisors.builder(sessions).build();
        String firstAnswer = SessionDemoSupport.ask(chatClient, sessionAdvisors, sessionId, FIRST_QUESTION);
        // 记忆 advisor 读的正是活跃视图：这里读到几条，第 2 轮请求就带上几条历史
        List<SessionEvent> historyBeforeSecondTurn = sessions.getEvents(sessionId, EventFilter.active());
        String secondAnswer = SessionDemoSupport.ask(chatClient, sessionAdvisors, sessionId, SECOND_QUESTION);
        return new TwoTurnRun(firstAnswer, secondAnswer, historyBeforeSecondTurn,
                sessions.getEvents(sessionId, EventFilter.all()));
    }

    /** 两轮对话的过程数据：两轮的回答、第 2 轮发出前活跃视图里的事件、两轮后的整份日志。 */
    record TwoTurnRun(String firstAnswer, String secondAnswer, List<SessionEvent> historyBeforeSecondTurn,
            List<SessionEvent> log) {
    }

}
