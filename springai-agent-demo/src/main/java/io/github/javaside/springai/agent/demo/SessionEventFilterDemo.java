package io.github.javaside.springai.agent.demo;

import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 示例 4：事件过滤——读日志、读视图、开窗口（对应官方文档 Session Memory → Event Filtering）。
 *
 * <p>示例 3 学的是「往日志里写」，这一课只做「读」。{@link EventFilter} 决定 {@code SessionService.getEvents(id, filter)}
 * 读回来什么：整份日志（{@link EventFilter#all()}）、视图（{@link EventFilter#active()}）、最近 n 条
 * （{@link EventFilter#lastN(int)}），再加按事件类型 / 消息类型筛。它是<b>读侧</b>的过滤器：被排除的事件仍在日志里，
 * 只是不出现在这一次的读结果中。
 *
 * <p>跑完记得住的一句话：<b>EventFilter 只决定「读回来什么」，从不改变日志；lastN(n) 的 n 是下限不是上限——
 * 窗口永远向前扩到回合起点。</b>
 *
 * <p>官方文档：<a href="https://docs.spring.io/spring-ai/reference/api/session/event-filter.html">Session Memory → Event Filtering</a>。
 */
public class SessionEventFilterDemo implements Demo {

    static final String SESSION_ID = "demo-filter";

    @Override
    public String title() {
        return "事件过滤：读日志、读视图、开窗口";
    }

    @Override
    public int order() {
        return 4;
    }

    @Override
    public void run() {
        FilterRun run = read(SessionDemoSupport.newSessions());

        System.out.println("沿用示例 3 的那段对话（3 个回合、" + run.log().size() + " 条事件，回合 2 含一次工具调用）。"
                + "本课只做读，不改任何东西。\n");

        System.out.println("① 读整份日志 vs 读视图");
        System.out.println("  EventFilter.all()      → " + run.all().size() + " 条    日志里的一切，"
                + "包括将来会被压缩覆盖的事件与压缩边界本身");
        System.out.println("  EventFilter.active()   → " + run.active().size() + " 条    视图：发给模型的那部分。"
                + "没压缩时与日志相同；示例 6 压缩后两者才分开\n");

        System.out.println("② 开窗口：lastN(n) 取最近 n 条——n 是下限，不是上限");
        System.out.println("  " + windowLine("lastN(4)", 4, run.log(), run.last4()));
        System.out.println("  " + windowLine("lastN(3)", 3, run.log(), run.last3()));
        System.out.println("  " + windowLine("lastN(2)", 2, run.log(), run.last2()));
        System.out.println("  " + windowLine("lastN(1)", 1, run.log(), run.last1()));
        System.out.println("  窗口永远对齐回合起点（isTurnStart）：模型不会拿到「没有工具调用的工具结果」，"
                + "也不会拿到「没有提问的回答」。\n");

        System.out.println("③ 按类型筛");
        System.out.println("  messageTypes(USER)     → " + describeWindow(run.log(), run.users()));
        System.out.println("  eventTypes(MESSAGE)    → " + run.messages().size()
                + " 条    （EventFilter.active() 就是 activeView(true) + eventTypes(MESSAGE)）");
        System.out.println("  再读 all()             → " + run.allAgain().size()
                + " 条    被筛掉的事件一直在日志里，过滤只影响这一次读的结果\n");

        System.out.println("过滤只决定「读回来什么」（读侧）；「哪些消息根本不存」是写侧的 MessageFilter，见示例 5 的 README。");
    }

    /** 在同一段对话上做七种读法，返回各自结果；顺序与打印顺序一致。 */
    static FilterRun read(SessionService sessions) {
        sessions.create(CreateSessionRequest.builder().id(SESSION_ID).build());
        SessionBasicsDemo.appendConversation(sessions, SESSION_ID);

        List<SessionEvent> log = sessions.getEvents(SESSION_ID, EventFilter.all());
        return new FilterRun(SESSION_ID, log, log, sessions.getEvents(SESSION_ID, EventFilter.active()),
                sessions.getEvents(SESSION_ID, EventFilter.lastN(4)), sessions.getEvents(SESSION_ID, EventFilter.lastN(3)),
                sessions.getEvents(SESSION_ID, EventFilter.lastN(2)), sessions.getEvents(SESSION_ID, EventFilter.lastN(1)),
                sessions.getEvents(SESSION_ID, EventFilter.builder().messageTypes(Set.of(MessageType.USER)).build()),
                sessions.getEvents(SESSION_ID, EventFilter.builder().eventTypes(Set.of(EventType.MESSAGE)).build()),
                sessions.getEvents(SESSION_ID, EventFilter.all()));
    }

    /** 一行窗口说明：读法 → 条数与在日志里的序号，再说明为什么比 n 多（比 n 多只可能是向前扩到了回合起点）。 */
    static String windowLine(String label, int n, List<SessionEvent> log, List<SessionEvent> window) {
        String note = window.size() > n
                ? "窗口落在回合中间，向前扩到回合起点 #" + (log.indexOf(window.get(0)) + 1)
                : "正好是一个完整的回合";
        return String.format("%s  → %s    %s", label, describeWindow(log, window), note);
    }

    /** 「6 条：#3 #4 #5 #6 #7 #8」——序号是事件在整份日志里的位置，不是在窗口里的下标。 */
    static String describeWindow(List<SessionEvent> log, List<SessionEvent> window) {
        return window.size() + " 条：" + window.stream()
                .map(e -> "#" + (log.indexOf(e) + 1))
                .collect(Collectors.joining(" "));
    }

    /** 七种读法的结果；{@code log} 与 {@code all} 是同一次读取。 */
    record FilterRun(String sessionId, List<SessionEvent> log, List<SessionEvent> all, List<SessionEvent> active,
            List<SessionEvent> last4, List<SessionEvent> last3, List<SessionEvent> last2, List<SessionEvent> last1,
            List<SessionEvent> users, List<SessionEvent> messages, List<SessionEvent> allAgain) {
    }

}
