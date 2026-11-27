package io.github.javaside.springai.agent.demo;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.session.SessionEvent;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionEventFilterDemoTest {

    @Test
    void windowsAreLowerBoundsExtendedToTheTurnStart() {
        SessionEventFilterDemo.FilterRun run = SessionEventFilterDemo.read(SessionDemoSupport.newSessions());

        assertEquals(8, run.all().size());
        assertEquals(8, run.active().size());
        // 日志：U1 A1 U2 A2[tool] T2 A2' U3 A3；lastN(4) 的原窗口 T2 A2' U3 A3 落在回合 2 中间，向前扩到 U2
        assertEquals(ids(run.log().subList(2, 8)), ids(run.last4()));
        assertEquals(ids(run.log().subList(2, 8)), ids(run.last3()));
        assertEquals(ids(run.log().subList(6, 8)), ids(run.last2()));
        // 只要 1 条也给 2 条：回答不能脱离它的问题
        assertEquals(ids(run.log().subList(6, 8)), ids(run.last1()));
        assertTrue(run.last1().get(0).isTurnStart());
    }

    @Test
    void typeFiltersChangeOnlyWhatAReadReturns() {
        SessionEventFilterDemo.FilterRun run = SessionEventFilterDemo.read(SessionDemoSupport.newSessions());

        assertEquals(3, run.users().size());
        assertTrue(run.users().stream().allMatch(e -> e.getMessageType() == MessageType.USER));
        assertEquals(8, run.messages().size());
        assertEquals(ids(run.log()), ids(run.allAgain()));
    }

    @Test
    void describeWindowNamesPositionsInTheLog() {
        SessionEventFilterDemo.FilterRun run = SessionEventFilterDemo.read(SessionDemoSupport.newSessions());

        assertEquals("6 条：#3 #4 #5 #6 #7 #8", SessionEventFilterDemo.describeWindow(run.log(), run.last4()));
        assertEquals("2 条：#7 #8", SessionEventFilterDemo.describeWindow(run.log(), run.last2()));
    }

    static List<String> ids(List<SessionEvent> events) {
        return events.stream().map(SessionEvent::getId).toList();
    }

}
