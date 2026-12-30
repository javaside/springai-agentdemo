package io.github.javaside.springai.codetui.agent.session;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.EventFilter;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class StrictSessionWriteTest {
    @Test
    void failedCasDoesNotPublish(@TempDir Path dir) throws Exception {
        var repo = new FileSessionRepository(dir);
        repo.save(Session.builder().id("s").build());
        var event = SessionEvent.builder().sessionId("s").message(new UserMessage("old")).build();
        repo.appendEvent(event);
        Files.createDirectory(dir.resolve("s.json.tmp"));
        try (var log = new ExpectedLog()) {
            assertAll(() -> assertThrows(IllegalStateException.class, () -> repo.appendEvents("s", List.of(event), 1)),
                    () -> assertThrows(IllegalStateException.class, () -> repo.replaceEvents("s", List.of(), 1)),
                    () -> assertEquals(2, log.failures()));
        }
        for (var source : List.of(repo, new FileSessionRepository(dir))) {
            assertEquals(1, source.getEventVersion("s"));
            assertEquals(List.of(event.getId()), source.findEvents("s", EventFilter.all()).stream().map(SessionEvent::getId).toList());
        }
    }

    // patch 的 ExpectedLog 只接 JUL；本仓库同步写 SLF4J，直接捕获 Logback 事件。
    public static final class ExpectedLog extends ListAppender<ILoggingEvent> implements AutoCloseable {
        private final Logger logger = (Logger) LoggerFactory.getLogger(FileSessionRepository.class);
        private final boolean additive = logger.isAdditive();
        public ExpectedLog() {
            start();
            logger.addAppender(this);
            logger.setAdditive(false);
        }
        public long failures() {
            return list.stream().filter(e -> e.getLevel() == Level.WARN && e.getFormattedMessage().contains("持久化会话 s 失败")).count();
        }
        @Override public void close() {
            logger.setAdditive(additive);
            logger.detachAppender(this);
            stop();
        }
    }
}
