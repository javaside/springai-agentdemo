package io.github.javaside.springai.agent.demo;

import org.junit.jupiter.api.Test;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionCustomEventDemoTest {

    @Test
    void customEventsStayInTheLogButNeverEnterTheView() {
        SessionCustomEventDemo.CustomEventRun run = SessionCustomEventDemo.play(SessionDemoSupport.newSessions());

        // U P A U P A U P A：3 个回合、3 条进度事件，共 9 条
        assertEquals(9, run.log().size());
        assertEquals(List.of(2, 5, 8), run.progress().stream().map(e -> run.log().indexOf(e) + 1).toList());
        assertTrue(run.progress().stream().allMatch(e -> e.getType().equals(SessionCustomEventDemo.PROGRESS)));
        assertTrue(run.progress().stream().noneMatch(SessionEvent::hasMessage));
        assertTrue(run.progress().stream().noneMatch(SessionEvent::isTurnStart));
        // 视图只认 MESSAGE 事件：6 条对话，进度事件一条也不在
        assertEquals(6, run.view().size());
        assertTrue(run.view().stream().allMatch(e -> e.getType().equals(EventType.MESSAGE)));
        assertEquals("write", run.newestProgress().getPayload().get("step"));
        assertEquals(80, run.newestProgress().getPayload().get("percent"));
    }

    @Test
    void versionCheckedAppendLetsOnlyOneWriterWin() {
        SessionCustomEventDemo.CustomEventRun run = SessionCustomEventDemo.play(SessionDemoSupport.newSessions());

        assertEquals(9, run.versionBefore());
        assertTrue(run.firstClaim());
        assertFalse(run.secondClaim());
        assertEquals(1, run.claims().size());
        assertEquals("worker-A", run.claims().get(0).getPayload().get("owner"));
        assertEquals(10, run.finalLog().size());
        // 成功的批次只推进一次版本：第二次（被拒的）没有写进任何东西
        assertEquals(run.versionBefore() + 1, run.versionAfter());
    }

    @Test
    void describePayloadSortsKeys() {
        // 键故意选成 Map.copyOf 的迭代序（percent, task, step, phase）与字典序不同的组合，不排序就会被这条断言抓住
        SessionEvent event = SessionEvent.builder().sessionId("s").type(SessionCustomEventDemo.PROGRESS)
                .payload("task", "天气").payload("phase", "research").payload("percent", 20).payload("step", "查").build();

        assertEquals("{percent=20, phase=research, step=查, task=天气}", SessionCustomEventDemo.describePayload(event));
    }

    @Test
    void tryClaimWithoutAStaleVersionStillWorks() {
        SessionService sessions = SessionDemoSupport.newSessions();
        sessions.create(CreateSessionRequest.builder().id("s").build());

        assertTrue(SessionCustomEventDemo.tryClaim(sessions, "s", "solo", sessions.getEventVersion("s")));
        assertEquals(1, sessions.getEvents("s", EventFilter.all()).size());
    }

}
