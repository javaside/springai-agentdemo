package io.github.javaside.springai.agent.demo;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionAlreadyExistsException;
import org.springframework.ai.session.SessionAttributes;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;

import java.time.Duration;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionBasicsDemoTest {

    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    static final DateTimeFormatter EXPIRY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    @Test
    void threeTurnsAppendEightEventsAndSplitIntoTurnsOfTwoFourTwo() {
        SessionBasicsDemo.BasicsRun run = SessionBasicsDemo.play(SessionDemoSupport.newSessions());

        assertEquals(List.of("USER", "ASSISTANT", "USER", "ASSISTANT", "TOOL", "ASSISTANT", "USER", "ASSISTANT"), types(run.log()));
        assertTrue(run.log().get(3).hasToolCalls());
        assertEquals(List.of(2, 4, 2), run.turns().stream().map(List::size).toList());
        assertTrue(run.turns().get(1).get(0).isTurnStart());
        assertFalse(run.turns().get(1).get(1).isTurnStart());
        // 没有压缩：视图就是整份日志
        assertEquals(ids(run.log()), ids(run.view()));
        assertEquals(8, run.activeMessages().size());
    }

    @Test
    void splitTurnsKeepsEventsBeforeTheFirstUserMessageInTheirOwnGroup() {
        SessionEvent reply = SessionEvent.builder().sessionId("s")
                .message(AssistantMessage.builder().content("先到的回答").build()).build();
        SessionEvent question = SessionEvent.builder().sessionId("s")
                .message(UserMessage.builder().text("问题").build()).build();
        SessionEvent answer = SessionEvent.builder().sessionId("s")
                .message(AssistantMessage.builder().content("回答").build()).build();

        List<List<SessionEvent>> turns = SessionBasicsDemo.splitTurns(List.of(reply, question, answer));

        assertEquals(List.of(List.of(reply), List.of(question, answer)), turns);
    }

    @Test
    void sessionCarriesIdentityAndOwnerNotMessages() {
        SessionBasicsDemo.BasicsRun run = SessionBasicsDemo.play(SessionDemoSupport.newSessions());

        assertEquals(SessionBasicsDemo.SESSION_ID, run.session().id());
        assertNotNull(run.session().expiresAt());
        assertEquals(Duration.ofDays(60), Duration.between(run.session().createdAt(), run.session().expiresAt()));
        assertEquals("alice", SessionAttributes.principalName(run.session()));
        assertEquals(List.of(SessionBasicsDemo.SESSION_ID), run.principalSessions().stream().map(Session::id).toList());
        assertEquals(List.of(SessionBasicsDemo.OTHER_SESSION_ID),
                run.otherPrincipalSessions().stream().map(Session::id).toList());
        String described = SessionBasicsDemo.describeSession(run.session(), ZONE);
        assertTrue(described.startsWith("会话 demo-basics：创建于 "));
        assertTrue(described.contains("过期于 " + EXPIRY.format(run.session().expiresAt().atZone(ZONE)) + "（服务默认 60 天）"),
                described);
        assertTrue(described.contains("metadata={principalName=alice}"));
    }

    @Test
    void creatingTheSameIdTwiceFailsAndLeavesTheSessionAlone() {
        SessionService sessions = SessionDemoSupport.newSessions();
        Session first = sessions.create(request(SessionBasicsDemo.SESSION_ID, "alice"));

        SessionAlreadyExistsException ex = assertThrows(SessionAlreadyExistsException.class,
                () -> sessions.create(request(SessionBasicsDemo.SESSION_ID, "mallory")));

        assertEquals("alice", SessionAttributes.principalName(sessions.findById(SessionBasicsDemo.SESSION_ID)));
        assertEquals(first.createdAt(), sessions.findOrCreate(request(SessionBasicsDemo.SESSION_ID, "mallory")).createdAt());
        assertEquals("alice", SessionAttributes.principalName(sessions.findById(SessionBasicsDemo.SESSION_ID)));
    }

    @Test
    void systemMessageIsRejectedByDefaultAndAcceptedWhenAllowed() {
        SessionBasicsDemo.BasicsRun run = SessionBasicsDemo.play(SessionDemoSupport.newSessions());

        // 异常来自「系统提示词是配置」那条规则，而不是别的参数校验
        assertTrue(run.systemMessageRejection().startsWith(
                "Storing a SystemMessage in session '" + SessionBasicsDemo.SESSION_ID + "' is disabled."),
                run.systemMessageRejection());
        assertFalse(run.systemMessageRejection().contains("must not be null"));
        assertFalse(types(run.log()).contains("SYSTEM"));

        SessionService allowing = DefaultSessionService.builder()
                .sessionRepository(InMemorySessionRepository.builder().build())
                .allowSystemMessages(true)
                .build();
        allowing.create(request("with-system", "alice"));
        allowing.appendMessage("with-system", new SystemMessage("Answer in French."));
        assertEquals(MessageType.SYSTEM, allowing.getEvents("with-system", EventFilter.all()).get(0).getMessageType());
    }

    @Test
    void renderLogMarksTurnStartsAndKeepsOneEventPerLine() {
        SessionBasicsDemo.BasicsRun run = SessionBasicsDemo.play(SessionDemoSupport.newSessions());

        List<String> lines = SessionBasicsDemo.renderLog(run.log(), ZONE);

        assertEquals(List.of("  ▶ #1", "    #2", "  ▶ #3", "    #4", "    #5", "    #6", "  ▶ #7", "    #8"),
                lines.stream().map(l -> l.substring(0, 6)).toList());
        assertTrue(lines.get(3).contains("🔧 searchDocs("));
        assertTrue(lines.get(4).contains("ChatMemory 是消息列表"));
        assertTrue(lines.get(4).contains("tool"));
    }

    static CreateSessionRequest request(String id, String principal) {
        return CreateSessionRequest.builder().id(id).metadata(SessionAttributes.PRINCIPAL_NAME, principal).build();
    }

    static List<String> types(List<SessionEvent> events) {
        return events.stream().map(e -> e.hasMessage() ? e.getMessageType().name() : e.getType().name()).toList();
    }

    static List<String> ids(List<SessionEvent> events) {
        return events.stream().map(SessionEvent::getId).toList();
    }

}
