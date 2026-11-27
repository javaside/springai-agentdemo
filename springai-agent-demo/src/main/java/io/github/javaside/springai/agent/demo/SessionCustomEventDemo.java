package io.github.javaside.springai.agent.demo;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionAttributes;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

/**
 * 示例 8：自定义事件（进阶）——把运行状态记进日志（对应官方文档 Session Memory → Extension Points 前两节）。
 *
 * <p>前面几课的事件都是 {@code MESSAGE}：包一条 user / assistant / tool 消息。但<b>事件类型就是一个名字</b>
 * （{@link EventType#of}），其它类型的事件用 {@code payload} 记任意运行状态——任务进度、认领、审批……
 * 它们和消息躺在同一份日志里，却永远不进视图、不参与压缩：视图只认 {@code MESSAGE} 事件。
 *
 * <p>日志只追加，所以「状态」不是一个会被改写的字段，而是<b>某类型最新的一条事件</b>；多个写者同时想改状态时，
 * 用带版本号的 {@code appendEvents(id, events, expectedVersion)}：版本对不上就返回 {@code false}，谁也不覆盖谁。
 *
 * <p>跑完记得住的一句话：<b>事件类型就是一个名字，数据放 payload；状态 = 某类型最新的一条事件；
 * 带版本号的 appendEvents 让两个写者只成一个。</b>
 *
 * <p>官方文档：<a href="https://docs.spring.io/spring-ai/reference/api/session/extending.html">Session Memory → Extension Points</a>。
 */
public class SessionCustomEventDemo implements Demo {

    static final String SESSION_ID = "demo-custom-event";

    /** 任务进度：应用自己的事件类型。名字要大写、可用点分；用自己的前缀（DEMO.）免得与框架将来的类型撞名。 */
    static final EventType PROGRESS = EventType.of("DEMO.PROGRESS");

    /** 认领：谁拿到了这个会话的处理权。 */
    static final EventType CLAIM = EventType.of("DEMO.CLAIM");

    @Override
    public String title() {
        return "自定义事件（进阶）：把运行状态记进日志";
    }

    @Override
    public int order() {
        return 8;
    }

    @Override
    public void run() {
        ZoneId zone = ZoneId.systemDefault();
        CustomEventRun run = play(SessionDemoSupport.newSessions());

        System.out.println("第一幕：自定义事件类型——EventType.of(\"DEMO.PROGRESS\")，数据放 payload");
        System.out.println("  日志（" + run.log().size() + " 条，只追加）——▶ 回合起点；进度事件夹在用户消息与回答之间：");
        renderLog(run.log(), zone).forEach(System.out::println);
        System.out.println("  active() 视图只有 " + run.view().size() + " 条 MESSAGE：自定义事件不进 prompt、不参与压缩（它们不是对话）。");
        System.out.println("  eventTypes(DEMO.PROGRESS) → " + SessionEventFilterDemo.describeWindow(run.log(), run.progress())
                + "（要用 eventTypes 从整份日志里读，视图里没有它们）\n");

        System.out.println("第二幕：状态 = 某类型最新的一条事件");
        System.out.println("  newest(DEMO.PROGRESS) → #" + (run.log().indexOf(run.newestProgress()) + 1) + " "
                + describePayload(run.newestProgress()));
        System.out.println("  日志只追加：要「改」状态，就再追加一条——旧的那条永远查得到「什么时候改的」。\n");

        System.out.println("第三幕：带版本号的追加——两个写者同时认领，只有一个成功");
        System.out.println("  两个写者都读到版本 v=" + run.versionBefore());
        System.out.println("  worker-A appendEvents(claim, " + run.versionBefore() + ") → " + run.firstClaim());
        System.out.println("  worker-B appendEvents(claim, " + run.versionBefore() + ") → " + run.secondClaim()
                + "    日志已经变了（A 刚追加过）：B 得重新读、重新决定");
        System.out.println("  eventTypes(DEMO.CLAIM) → " + run.claims().size() + " 条："
                + describePayload(run.claims().get(0)));
        System.out.println("  现在日志 " + run.finalLog().size() + " 条，版本 " + run.versionAfter() + "（成功的批次只推进一次）。");
    }

    /** 本课的全部动作：追加 3 个带进度事件的回合，读日志 / 视图 / 进度，取最新进度，两个写者用同一版本认领。 */
    static CustomEventRun play(SessionService sessions) {
        sessions.create(CreateSessionRequest.builder()
                .id(SESSION_ID)
                .metadata(SessionAttributes.PRINCIPAL_NAME, "alice")
                .build());
        appendTask(sessions, SESSION_ID);

        List<SessionEvent> log = sessions.getEvents(SESSION_ID, EventFilter.all());
        List<SessionEvent> progress = sessions.getEvents(SESSION_ID, EventFilter.builder().eventTypes(Set.of(PROGRESS)).build());
        // 状态 = 某类型最新的一条：先按类型筛，再取最后一条（lastN(1) 对非消息事件不做回合扩展）
        SessionEvent newest = sessions
                .getEvents(SESSION_ID, EventFilter.builder().eventTypes(Set.of(PROGRESS)).lastN(1).build())
                .get(0);

        long version = sessions.getEventVersion(SESSION_ID);
        boolean first = tryClaim(sessions, SESSION_ID, "worker-A", version);
        boolean second = tryClaim(sessions, SESSION_ID, "worker-B", version);

        return new CustomEventRun(SESSION_ID, log, sessions.getEvents(SESSION_ID, EventFilter.active()), progress, newest,
                version, first, second,
                sessions.getEvents(SESSION_ID, EventFilter.builder().eventTypes(Set.of(CLAIM)).build()),
                sessions.getEventVersion(SESSION_ID), sessions.getEvents(SESSION_ID, EventFilter.all()));
    }

    /** 3 个回合，每个回合里用户消息与回答之间夹一条进度事件：U P A U P A U P A。 */
    private static void appendTask(SessionService sessions, String sessionId) {
        String[][] turns = {
                { "帮我查一下明天的天气，再整理成一句提醒。", "research", "20", "明天晴，26℃。" },
                { "顺便看看后天呢？", "write", "50", "后天多云，22℃。" },
                { "两条合成一句。", "write", "80", "明天晴 26℃，后天多云 22℃，适合出门。" } };
        for (String[] turn : turns) {
            sessions.appendMessage(sessionId, UserMessage.builder().text(turn[0]).build());
            sessions.appendEvent(SessionEvent.builder()
                    .sessionId(sessionId)
                    .type(PROGRESS)
                    .payload("step", turn[1])
                    .payload("percent", Integer.parseInt(turn[2]))
                    .build());
            sessions.appendMessage(sessionId, AssistantMessage.builder().content(turn[3]).build());
        }
    }

    /**
     * 用带版本号的追加写一条认领事件：只有日志仍是 {@code expectedVersion} 时的那一份才写得进去。
     * 返回 {@code false} 不代表出错，只代表「有人在中间写了东西」——调用方应重新读状态再决定。
     */
    static boolean tryClaim(SessionService sessions, String sessionId, String owner, long expectedVersion) {
        SessionEvent claim = SessionEvent.builder().sessionId(sessionId).type(CLAIM).payload("owner", owner).build();
        return sessions.appendEvents(sessionId, List.of(claim), expectedVersion);
    }

    /** 一行一条；自定义事件没有消息，渲染成「类型 + payload」。 */
    static List<String> renderLog(List<SessionEvent> log, ZoneId zone) {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < log.size(); i++) {
            SessionEvent event = log.get(i);
            String line = (event.isTurnStart() ? "  ▶ " : "    ") + SessionDemoSupport.describeEvent(i + 1, event, zone);
            lines.add(event.hasMessage() ? line : line + "  " + describePayload(event));
        }
        return lines;
    }

    /** {@code {percent=20, step=research}}：键排序，输出稳定。 */
    static String describePayload(SessionEvent event) {
        return new TreeMap<>(event.getPayload()).toString();
    }

    /** 本课的过程数据：认领前的日志 / 视图 / 进度事件、最新进度、认领前的版本、两次认领的结果、认领事件、认领后的版本与日志。 */
    record CustomEventRun(String sessionId, List<SessionEvent> log, List<SessionEvent> view,
            List<SessionEvent> progress, SessionEvent newestProgress, long versionBefore, boolean firstClaim,
            boolean secondClaim, List<SessionEvent> claims, long versionAfter, List<SessionEvent> finalLog) {
    }

}
