package io.github.javaside.springai.codetui.agent.skill;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SkillEnablementStore：{@code <root>/.codetui/skills.json} 的读写语义。
 *
 * <p>日志断言照 {@code ThinkingConfigStoreTest}：logback {@link ListAppender} 接管类 logger，
 * 预期 WARN 的用例显式断言条数与文案，预期静默的用例断言零条——不许裸静音。
 */
class SkillEnablementStoreTest {

    @Test
    void roundTrip(@TempDir Path root) {
        SkillEnablementStore store = SkillEnablementStore.load(root);
        assertTrue(store.setDisabled("hyperframes", true));
        assertTrue(store.setDisabled("brainstorming", true));
        assertTrue(store.save());

        assertEquals(List.of("hyperframes", "brainstorming"), List.copyOf(SkillEnablementStore.load(root).disabled()),
                "落盘再读回应保持插入序");
    }

    @Test
    void missingFileIsEmptyAndSilent(@TempDir Path root) {
        ListAppender<ILoggingEvent> appender = attach();
        try {
            assertTrue(SkillEnablementStore.load(root).disabled().isEmpty());
            assertTrue(appender.list.isEmpty(), "文件缺失是常态，不该有日志");
        } finally {
            detach(appender);
        }
    }

    @Test
    void missingDisabledKeyMeansEmptyAndSilent(@TempDir Path root) throws Exception {
        writeConfig(root, "{\"version\":1}");
        ListAppender<ILoggingEvent> appender = attach();
        try {
            assertTrue(SkillEnablementStore.load(root).disabled().isEmpty());
            assertTrue(appender.list.isEmpty(), "disabled 缺省视为空，不是错误");
        } finally {
            detach(appender);
        }
    }

    @Test
    void unknownTopLevelKeysAreIgnored(@TempDir Path root) throws Exception {
        writeConfig(root, "{\"version\":1,\"disabled\":[\"a\"],\"future\":1}");
        assertEquals(Set.of("a"), SkillEnablementStore.load(root).disabled());
    }

    @Test
    void wrongVersionIsRejected(@TempDir Path root) throws Exception {
        assertRejected(root, "{\"version\":2,\"disabled\":[]}");
    }

    @Test
    void nullDisabledArrayIsRejected(@TempDir Path root) throws Exception {
        assertRejected(root, "{\"version\":1,\"disabled\":null}");
    }

    @Test
    void nonStringEntryIsRejected(@TempDir Path root) throws Exception {
        assertRejected(root, "{\"version\":1,\"disabled\":[\"a\",1]}");
    }

    @Test
    void duplicateKeyIsRejected(@TempDir Path root) throws Exception {
        assertRejected(root, "{\"version\":1,\"disabled\":[],\"disabled\":[\"a\"]}");
    }

    @Test
    void rootNotObjectIsRejected(@TempDir Path root) throws Exception {
        assertRejected(root, "[]");
    }

    @Test
    void malformedFileIsLeftUntouched(@TempDir Path root) throws Exception {
        Path file = writeConfig(root, "{");
        assertRejected(root, "{");
        assertEquals("{", Files.readString(file), "读侧判定非法后原文件必须一字不动");
        assertTrue(Files.isRegularFile(file), "坏文件不得被删除或替换");
    }

    @Test
    void roundTripKeepsNamesNeedingEscapes(@TempDir Path root) {
        SkillEnablementStore store = SkillEnablementStore.load(root);
        for (String name : List.of("c++", "a\"b", "back\\slash", "中文 名")) {
            store.setDisabled(name, true);
        }
        assertTrue(store.save());

        assertEquals(Set.of("c++", "a\"b", "back\\slash", "中文 名"), SkillEnablementStore.load(root).disabled(),
                "含引号 / 反斜杠 / 空白的技能名应经 JSON 转义往返不坏");
    }

    @Test
    void sameStateReturnsFalse(@TempDir Path root) {
        SkillEnablementStore store = SkillEnablementStore.load(root);
        assertTrue(store.setDisabled("a", true));
        assertFalse(store.setDisabled("a", true), "已是禁用态不应报告变化");
        assertTrue(store.setDisabled("a", false));
        assertFalse(store.setDisabled("a", false), "已是启用态不应报告变化");
    }

    @Test
    void setDisabledKeepsUnrelatedEntries(@TempDir Path root) {
        SkillEnablementStore store = SkillEnablementStore.load(root);
        store.setDisabled("ghost-never-on-disk", true);   // 陈旧条目：目录早已不在
        store.setDisabled("a", true);
        store.setDisabled("a", false);
        assertEquals(Set.of("ghost-never-on-disk"), store.disabled(), "启用一个技能不得顺手清掉别的禁用项");
    }

    @Test
    void blankNameIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> SkillEnablementStore.inMemory().setDisabled(" ", true));
    }

    @Test
    void saveCreatesParentDirectoriesAndWritesVersionedJson(@TempDir Path root) throws Exception {
        SkillEnablementStore store = SkillEnablementStore.load(root);
        store.setDisabled("a", true);
        assertTrue(store.save());

        JsonNode doc = JsonMapper.builder().build().readTree(Files.readString(SkillEnablementStore.fileFor(root)));
        assertEquals(1, doc.get("version").intValue());
        assertEquals(1, doc.get("disabled").size());
        assertEquals("a", doc.get("disabled").get(0).stringValue());
    }

    @Test
    void saveFailureReturnsFalseAndKeepsMemoryState(@TempDir Path root) throws Exception {
        Path file = SkillEnablementStore.fileFor(root);
        Files.createDirectories(file);                       // 把目标路径占成非空目录 → 写入必然失败
        Files.writeString(file.resolve("occupant"), "x");
        ListAppender<ILoggingEvent> appender = attach();
        SkillEnablementStore store = SkillEnablementStore.load(root);
        try {
            store.setDisabled("a", true);
            assertFalse(store.save(), "落盘失败必须如实返回 false");
            assertEquals(Set.of("a"), store.disabled(), "落盘失败时内存态仍生效（仅本次运行）");
            List<ILoggingEvent> failures = appender.list.stream()
                    .filter(e -> e.getFormattedMessage().contains("没能落盘")).toList();
            assertEquals(1, failures.size(), "应恰好一条「没能落盘」");
            assertEquals(Level.WARN, failures.get(0).getLevel(), "落盘失败是 WARN——log.warn 降成 info 这里要红");
        } finally {
            detach(appender);
        }
    }

    @Test
    void nullRootGivesInMemoryStore() {
        SkillEnablementStore store = SkillEnablementStore.load(null);
        store.setDisabled("x", true);
        assertTrue(store.save());
        assertEquals(Set.of("x"), store.disabled());
    }

    /** 写入一份配置，断言 load 判非法：空集 + 恰好一条 WARN。 */
    private static void assertRejected(Path root, String json) throws Exception {
        writeConfig(root, json);
        ListAppender<ILoggingEvent> appender = attach();
        try {
            assertTrue(SkillEnablementStore.load(root).disabled().isEmpty(), "非法配置应按全部启用处理");
            assertEquals(1, appender.list.size(), "应恰好一条 WARN");
            assertEquals(Level.WARN, appender.list.get(0).getLevel(), "应为 WARN 级别——log.warn 降成 info 这里要红");
            assertTrue(appender.list.get(0).getFormattedMessage().contains("不是合法配置"),
                    "WARN 文案应说明「不是合法配置」，实际：" + appender.list.get(0).getFormattedMessage());
        } finally {
            detach(appender);
        }
    }

    private static Path writeConfig(Path root, String json) throws Exception {
        Path file = SkillEnablementStore.fileFor(root);
        Files.createDirectories(file.getParent());
        Files.writeString(file, json);
        return file;
    }

    private static ListAppender<ILoggingEvent> attach() {
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        ((Logger) LoggerFactory.getLogger(SkillEnablementStore.class)).addAppender(appender);
        return appender;
    }

    private static void detach(ListAppender<ILoggingEvent> appender) {
        ((Logger) LoggerFactory.getLogger(SkillEnablementStore.class)).detachAppender(appender);
    }
}
