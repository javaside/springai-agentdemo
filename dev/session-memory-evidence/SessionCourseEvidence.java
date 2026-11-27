import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionAlreadyExistsException;
import org.springframework.ai.session.SessionAttributes;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.compaction.CompactionBoundary;
import org.springframework.ai.session.compaction.TurnCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;

import java.util.List;
import java.util.Set;

/**
 * Session 课程（示例 3 / 4 / 8）设计稿的取证程序：不联网、不需要 API key，只用 SessionService。
 *
 * <p>实测：① 手工构造带工具调用的回合并追加，hasToolCalls / getMessageType 是否如预期；② create 两次 / findOrCreate；
 * ③ findByMetadata(PRINCIPAL_NAME)；④ 三种读法（all / active / lastN）与按类型筛；⑤ compact 后边界的 payload；
 * ⑥ 自定义事件类型、状态取最新一条、带版本号的 appendEvents；⑦ 存 SystemMessage 被拒绝的异常文案。
 *
 * <p>复跑（在仓库根目录）：
 * <pre>{@code
 * mvn -q -pl springai-agent-demo -am package -DskipTests
 * mvn -q -pl springai-agent-demo dependency:build-classpath -Dmdep.outputFile=/tmp/agent-cp.txt
 * mkdir -p /tmp/session-course-evidence
 * javac --release 17 -encoding UTF-8 -cp "$(cat /tmp/agent-cp.txt)" -d /tmp/session-course-evidence \
 *     dev/session-memory-evidence/SessionCourseEvidence.java
 * java -Dfile.encoding=UTF-8 -Dlogback.configurationFile=springai-agent-demo/src/main/resources/logback.xml \
 *     -cp "/tmp/session-course-evidence:$(cat /tmp/agent-cp.txt)" SessionCourseEvidence
 * }</pre>
 */
public class SessionCourseEvidence {

    static final EventType PROGRESS = EventType.of("DEMO.PROGRESS");

    static final EventType CLAIM = EventType.of("DEMO.CLAIM");

    public static void main(String[] args) {
        SessionService sessions = DefaultSessionService.builder()
                .sessionRepository(InMemorySessionRepository.builder().build())
                .build();

        System.out.println("===== ① 手工追加 3 个回合（回合 2 带工具调用）=====");
        Session alice = sessions.create(CreateSessionRequest.builder().id("alice-1")
                .metadata(SessionAttributes.PRINCIPAL_NAME, "alice").build());
        System.out.println("session.id=" + alice.id() + " createdAt=" + alice.createdAt() + " expiresAt=" + alice.expiresAt()
                + " metadata=" + alice.metadata() + " principalName=" + SessionAttributes.principalName(alice));
        sessions.appendMessage("alice-1", UserMessage.builder().text("Spring AI 的 Session 是什么？").build());
        sessions.appendMessage("alice-1", AssistantMessage.builder().content("它是一份只追加的事件日志。").build());
        sessions.appendMessage("alice-1", UserMessage.builder().text("那它和 ChatMemory 有什么区别？").build());
        sessions.appendMessage("alice-1", AssistantMessage.builder().content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall("call-1", "function", "searchDocs", "{\"query\":\"ChatMemory vs Session\"}")))
                .build());
        sessions.appendMessage("alice-1", ToolResponseMessage.builder()
                .responses(List.of(new ToolResponseMessage.ToolResponse("call-1", "searchDocs", "ChatMemory 是消息列表；Session 是事件日志。")))
                .build());
        sessions.appendMessage("alice-1", AssistantMessage.builder().content("区别在于：事件带 id / 时间 / 类型，只会追加。").build());
        sessions.appendMessage("alice-1", UserMessage.builder().text("举个例子？").build());
        sessions.appendMessage("alice-1", AssistantMessage.builder().content("比如压缩：只追加一条边界，不改写日志。").build());
        List<SessionEvent> log = sessions.getEvents("alice-1", EventFilter.all());
        System.out.println("日志条数=" + log.size() + " 类型序列=" + log.stream().map(e -> e.hasMessage() ? e.getMessageType().name() : e.getType().name()).toList());
        System.out.println("#4 hasToolCalls=" + log.get(3).hasToolCalls() + " type=" + log.get(3).getType() + " isTurnStart=" + log.get(3).isTurnStart());
        System.out.println("#5 getText=" + log.get(4).getMessage().getText() + " (ToolResponseMessage.getText 应为 null 或空)");
        System.out.println("isTurnStart 序列=" + log.stream().map(e -> e.isTurnStart() ? "▶" : "·").toList());
        System.out.println("getActiveMessages 条数=" + sessions.getActiveMessages("alice-1").size()
                + " 视图 id 与日志相同=" + eventIds(sessions.getEvents("alice-1", EventFilter.active())).equals(eventIds(log)));

        System.out.println("\n===== ② create 两次 / findOrCreate =====");
        Session bob = sessions.create(CreateSessionRequest.builder().id("bob-1").metadata(SessionAttributes.PRINCIPAL_NAME, "bob").build());
        try {
            sessions.create(CreateSessionRequest.builder().id("alice-1").metadata(SessionAttributes.PRINCIPAL_NAME, "mallory").build());
            System.out.println("第二次 create 竟然成功了（不应该）");
        }
        catch (SessionAlreadyExistsException ex) {
            System.out.println("第二次 create → " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
        Session again = sessions.findOrCreate(CreateSessionRequest.builder().id("alice-1").metadata(SessionAttributes.PRINCIPAL_NAME, "mallory").build());
        System.out.println("findOrCreate(alice-1).createdAt 与原会话相同=" + again.createdAt().equals(alice.createdAt())
                + " principalName 仍为=" + SessionAttributes.principalName(again));
        System.out.println("findByMetadata(alice)=" + sessionIds(sessions.findByMetadata(SessionAttributes.PRINCIPAL_NAME, "alice"))
                + " findByMetadata(bob)=" + sessionIds(sessions.findByMetadata(SessionAttributes.PRINCIPAL_NAME, "bob"))
                + " findByMetadata(nobody)=" + sessions.findByMetadata(SessionAttributes.PRINCIPAL_NAME, "nobody").size());
        System.out.println("bob.expiresAt=" + bob.expiresAt() + "（距 createdAt 的天数="
                + java.time.Duration.between(bob.createdAt(), bob.expiresAt()).toDays() + "）");

        System.out.println("\n===== ③ 三种读法与按类型筛 =====");
        System.out.println("all()=" + sessions.getEvents("alice-1", EventFilter.all()).size()
                + " active()=" + sessions.getEvents("alice-1", EventFilter.active()).size());
        for (int n : new int[] { 4, 3, 2, 1 }) {
            List<SessionEvent> w = sessions.getEvents("alice-1", EventFilter.lastN(n));
            System.out.println("lastN(" + n + ") → " + w.size() + " 条：" + positions(log, w));
        }
        List<SessionEvent> users = sessions.getEvents("alice-1", EventFilter.builder().messageTypes(Set.of(MessageType.USER)).build());
        System.out.println("messageTypes(USER)=" + users.size() + " 条：" + positions(log, users));
        System.out.println("eventTypes(MESSAGE)=" + sessions.getEvents("alice-1", EventFilter.builder().eventTypes(Set.of(EventType.MESSAGE)).build()).size()
                + " 再读 all()=" + sessions.getEvents("alice-1", EventFilter.all()).size());
        System.out.println("merge: lastN(4).merge(active()) → window=" + EventFilter.lastN(4).merge(EventFilter.active()).window()
                + " activeView=" + EventFilter.lastN(4).merge(EventFilter.active()).activeView()
                + " eventTypes=" + EventFilter.lastN(4).merge(EventFilter.active()).eventTypes());

        System.out.println("\n===== ④ compact 后边界的 payload =====");
        var result = sessions.compact("alice-1", new TurnCountTrigger(1), WindowCompactionStrategy.builder().lastTurns(1).build());
        System.out.println("isUnchanged=" + result.isUnchanged() + " covered=" + result.coveredEvents().size()
                + " preserved=" + result.preservedEvents().size() + " pinned=" + result.pinnedEvents().size());
        List<SessionEvent> log2 = sessions.getEvents("alice-1", EventFilter.all());
        SessionEvent boundary = log2.get(log2.size() - 1);
        System.out.println("日志末条 type=" + boundary.getType() + " hasMessage=" + boundary.hasMessage());
        CompactionBoundary b = CompactionBoundary.from(boundary);
        System.out.println("boundary.id=" + b.id());
        System.out.println("boundary.pinnedEventIds=" + b.pinnedEventIds().size() + " summaryEventIds=" + b.summaryEventIds().size());
        System.out.println("boundary.preservedEventIds 位置=" + positions(log2, log2.stream().filter(e -> b.preservedEventIds().contains(e.getId())).toList())
                + " coveredEventCount=" + b.coveredEventCount() + " tokensEstimatedSaved=" + b.tokensEstimatedSaved() + " strategy=" + b.strategy());
        System.out.println("边界 payload 原始键=" + boundary.getPayload().keySet());
        System.out.println("compact 后 active()=" + positions(log2, sessions.getEvents("alice-1", EventFilter.active())));

        System.out.println("\n===== ⑤ 自定义事件、状态取最新、带版本号追加 =====");
        Session carol = sessions.create(CreateSessionRequest.builder().id("carol-1").build());
        sessions.appendMessage("carol-1", UserMessage.builder().text("帮我查一下天气").build());
        sessions.appendEvent(SessionEvent.builder().sessionId("carol-1").type(PROGRESS).payload("step", "research").payload("percent", 20).build());
        sessions.appendMessage("carol-1", AssistantMessage.builder().content("好的，正在查。").build());
        List<SessionEvent> progress = sessions.getEvents("carol-1", EventFilter.builder().eventTypes(Set.of(PROGRESS)).build());
        System.out.println("PROGRESS 条数=" + progress.size() + " type=" + progress.get(0).getType() + " hasMessage=" + progress.get(0).hasMessage()
                + " isTurnStart=" + progress.get(0).isTurnStart() + " payload=" + progress.get(0).getPayload()
                + " payload().get(\"percent\") 的类型=" + progress.get(0).getPayload().get("percent").getClass().getSimpleName());
        System.out.println("active() 条数=" + sessions.getEvents("carol-1", EventFilter.active()).size() + "（3 条日志里只有 2 条 MESSAGE）");
        long v = sessions.getEventVersion("carol-1");
        System.out.println("version=" + v);
        boolean a = tryClaim(sessions, "carol-1", "worker-A", v);
        boolean b2 = tryClaim(sessions, "carol-1", "worker-B", v);
        System.out.println("A appendEvents(v)=" + a + " B appendEvents(同 v)=" + b2 + " version 之后=" + sessions.getEventVersion("carol-1"));
        List<SessionEvent> claims = sessions.getEvents("carol-1", EventFilter.builder().eventTypes(Set.of(CLAIM)).build());
        System.out.println("CLAIM 条数=" + claims.size() + " owner=" + claims.get(0).getPayload().get("owner"));
        try {
            EventType.of("demo.progress");
            System.out.println("小写事件名竟然通过了（不应该）");
        }
        catch (IllegalArgumentException ex) {
            System.out.println("EventType.of(\"demo.progress\") → IllegalArgumentException: " + ex.getMessage());
        }

        System.out.println("\n===== ⑥ 存 SystemMessage =====");
        try {
            sessions.appendMessage("carol-1", new SystemMessage("You are a helpful assistant."));
            System.out.println("存 SystemMessage 竟然成功了（不应该）");
        }
        catch (IllegalArgumentException ex) {
            System.out.println("appendMessage(SystemMessage) → " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
        SessionService allowing = DefaultSessionService.builder()
                .sessionRepository(InMemorySessionRepository.builder().build()).allowSystemMessages(true).build();
        allowing.create(CreateSessionRequest.builder().id("s").build());
        allowing.appendMessage("s", new SystemMessage("Answer in French."));
        allowing.appendMessage("s", new SystemMessage("Answer in German."));
        System.out.println("allowSystemMessages(true)：日志 " + allowing.getEvents("s", EventFilter.all()).size()
                + " 条，类型=" + allowing.getEvents("s", EventFilter.all()).stream().map(e -> e.getMessageType().name()).toList());

        System.out.println("\n===== ⑦ 不存在的会话直接 append =====");
        try {
            sessions.appendMessage("no-such-session", UserMessage.builder().text("hi").build());
        }
        catch (IllegalArgumentException ex) {
            System.out.println("appendMessage(不存在的会话) → IllegalArgumentException: " + ex.getMessage());
        }
    }

    static boolean tryClaim(SessionService sessions, String sessionId, String owner, long expectedVersion) {
        SessionEvent claim = SessionEvent.builder().sessionId(sessionId).type(CLAIM).payload("owner", owner).build();
        return sessions.appendEvents(sessionId, List.of(claim), expectedVersion);
    }

    static List<Integer> positions(List<SessionEvent> log, List<SessionEvent> events) {
        return events.stream().map(e -> log.indexOf(e) + 1).toList();
    }

    static List<String> sessionIds(List<Session> sessions) {
        return sessions.stream().map(Session::id).toList();
    }

    static List<String> eventIds(List<SessionEvent> events) {
        return events.stream().map(SessionEvent::getId).toList();
    }

}
