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
    @Test void staleTemporaryFileDoesNotBlockWrites(@TempDir Path dir) throws Exception {
        var repo = new FileSessionRepository(dir);
        repo.save(Session.builder().id("s").build());
        var stale = Files.writeString(dir.resolve("s.json.tmp"), "他人的残留");
        var event = SessionEvent.builder().sessionId("s").message(new UserMessage("新内容")).build();
        assertTrue(repo.appendEvents("s", List.of(event), 0));
        assertEquals(1, new FileSessionRepository(dir).getEventVersion("s"));
        assertEquals("他人的残留", Files.readString(stale));
        try (var files = Files.list(dir)) {
            assertEquals(2, files.count());
        }
    }

    // 目标被目录占用，即使测试进程有特权也无法提交；恢复后可验证原件和重试。
    public static void blockWrite(Path dir) {
        try {
            Files.move(dir.resolve("s.json"), dir.resolve("original"));
            Files.createDirectory(dir.resolve("s.json"));
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    public static void restore(Path dir) throws java.io.IOException {
        Files.delete(dir.resolve("s.json"));
        Files.move(dir.resolve("original"), dir.resolve("s.json"));
    }

    @Test
    void failedCasDoesNotPublish(@TempDir Path dir) throws Exception {
        var repo = new FileSessionRepository(dir);
        repo.save(Session.builder().id("s").build());
        var event = SessionEvent.builder().sessionId("s").message(new UserMessage("old")).build();
        repo.appendEvent(event);
        blockWrite(dir);
        try (var log = new ExpectedLog()) {
            assertAll(() -> assertThrows(IllegalStateException.class, () -> repo.appendEvents("s", List.of(event), 1)),
                    () -> assertThrows(IllegalStateException.class, () -> repo.replaceEvents("s", List.of(), 1)),
                    () -> assertEquals(2, log.failures()));
        }
        restore(dir);
        try (var files = Files.list(dir)) {
            assertEquals(1, files.count());
        }
        for (var source : List.of(repo, new FileSessionRepository(dir))) {
            assertEquals(1, source.getEventVersion("s"));
            assertEquals(List.of(event.getId()), source.findEvents("s", EventFilter.all()).stream().map(SessionEvent::getId).toList());
        }
    }

    @Test void foldCannotOverwriteDivergedDisk(@TempDir Path dir) throws Exception {
        var repo = new FileSessionRepository(dir);
        repo.save(Session.builder().id("s").build());
        var pending = SessionEvent.builder().sessionId("s").message(new UserMessage("原件")).build();
        repo.appendEvent(pending);
        try (var append = repo.trackUser("s"); var log = new ExpectedLog()) {
            append.fold(pending, 1);
            var disk = dir.resolve("s.json");
            String changed = Files.readString(disk).replace("原件", "另一个版本");
            Files.writeString(disk, changed);
            var user = UserMessage.builder().text("合并").metadata(java.util.Map.of(
                    FileSessionRepository.TURN_TOKEN, append.token())).build();
            assertThrows(IllegalStateException.class,
                    () -> repo.appendEvent(SessionEvent.builder().sessionId("s").message(user).build()));
            assertEquals(1, log.failures());
            assertEquals(changed, Files.readString(disk));
        }
    }

    @Test void strictWriteNeverFollowsTemporaryLink(@TempDir Path dir) throws Exception {
        var repo = new FileSessionRepository(dir);
        repo.save(Session.builder().id("s").build());
        var original = dir.resolve("s.json");
        var before = Files.readString(original);
        var target = Files.move(original, dir.resolve("target"));
        Files.createSymbolicLink(original, target);
        var stale = Files.createSymbolicLink(dir.resolve("s.json.tmp"), target);
        try (var log = new ExpectedLog()) {
            var event = SessionEvent.builder().sessionId("s").message(new UserMessage("不能覆盖")).build();
            assertThrows(IllegalStateException.class, () -> repo.appendEvents("s", List.of(event), 0));
            assertEquals(1, log.failures());
            assertEquals(target, Files.readSymbolicLink(stale));
            assertEquals(target, Files.readSymbolicLink(original));
            assertEquals(before, Files.readString(original));
            assertEquals(0, repo.getEventVersion("s"));
        }
    }

    @Test void trackedUserAppendAndWithdrawalAreStrict(@TempDir Path dir) throws Exception {
        var repo = new FileSessionRepository(dir);
        repo.save(Session.builder().id("s").build());
        try (var log = new ExpectedLog()) {
            for (boolean failAppend : List.of(true, false)) {
                try (var append = repo.trackUser("s")) {
                    var user = UserMessage.builder().text("待发").metadata(java.util.Map.of(
                            FileSessionRepository.TURN_TOKEN, append.token())).build();
                    var event = SessionEvent.builder().sessionId("s").message(user).build();
                    if (!failAppend) repo.appendEvent(event);
                    blockWrite(dir);
                    if (failAppend) {
                        assertThrows(IllegalStateException.class, () -> repo.appendEvent(event));
                        assertNull(append.receipt());
                    } else {
                        assertEquals(event.getId(), append.receipt().id());
                        assertThrows(IllegalStateException.class, () -> repo.replaceEvents("s", List.of(), append.receipt().version()));
                    }
                    restore(dir);
                    for (var source : List.of(repo, new FileSessionRepository(dir))) {
                        assertEquals(failAppend ? 0 : 1, source.getEventVersion("s"));
                        assertEquals(failAppend ? List.of() : List.of(event.getId()),
                                source.findEvents("s", EventFilter.all()).stream().map(SessionEvent::getId).toList());
                    }
                }
            }
            assertEquals(2, log.failures());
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
