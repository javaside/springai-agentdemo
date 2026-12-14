package io.github.javaside.springai.codetui.agent.skill;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springaicommunity.agent.tools.SkillsTool;
import org.springaicommunity.agent.utils.Skills;
import org.springframework.ai.tool.ToolCallback;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * SkillToolFactory：绕过库 Builder 直接构建 {@code Skill} 工具。
 *
 * <p>为什么绕过 Builder：它只收「目录」，而 {@code Skills.loadDirectory} 是递归扫描——按胜出的技能目录重读会把
 * 子目录里的 {@code SKILL.md} 一并装回（嵌套布局下被禁用的子技能会漏回工具）；且 {@code uniqueByName} 是先注册者胜，
 * 整层目录按用户层在前喂进去时同名技能会路由到用户级（见 {@link SkillCatalog}）。工厂从<b>已去重的胜者表</b>构建，
 * 只读一次盘。代价是库的 {@code TOOL_DESCRIPTION_TEMPLATE} 是 private，只能抄一份——下面两个用例分别钉住
 * 「副本没漂」与「产物与 Builder 同构」。
 */
class SkillToolFactoryTest {

    /** 模板副本守卫：库改了 TOOL_DESCRIPTION_TEMPLATE（或改了字段名）这里必须红，升级时据此复核副本。 */
    @Test
    void templateMatchesUpstream() throws Exception {
        Field field = SkillsTool.class.getDeclaredField("TOOL_DESCRIPTION_TEMPLATE");
        field.setAccessible(true);
        assertEquals(field.get(null), SkillToolFactory.toolDescriptionTemplate(),
                "描述模板必须是库 0.14.0 TOOL_DESCRIPTION_TEMPLATE 的逐字副本");
    }

    /** 等价性：同一批技能下，工厂产物与库 Builder 产物逐字相等（name / inputSchema / description / call）。 */
    @Test
    void equivalentToLibraryBuilder(@TempDir Path layer) throws Exception {
        writeSkill(layer, "alpha", "甲技能。");
        writeSkill(layer, "beta", "乙技能。");
        List<SkillsTool.Skill> loaded = Skills.loadDirectory(layer.toString());

        ToolCallback ours = SkillToolFactory.build(loaded);
        ToolCallback theirs = SkillsTool.builder().addSkillsDirectory(layer.toString()).build();

        assertEquals(theirs.getToolDefinition().name(), ours.getToolDefinition().name());
        assertEquals(theirs.getToolDefinition().inputSchema(), ours.getToolDefinition().inputSchema());
        assertEquals(theirs.getToolDefinition().description(), ours.getToolDefinition().description(),
                "描述模板与 <available_skills> XML 都应与 Builder 逐字一致");
        assertEquals(theirs.call("{\"command\":\"beta\"}"), ours.call("{\"command\":\"beta\"}"),
                "call 返回应含同样的 Base directory 前缀与正文");
    }

    @Test
    void buildRejectsEmpty() {
        assertThrows(IllegalArgumentException.class, () -> SkillToolFactory.build(List.of()));
    }

    private static void writeSkill(Path layer, String name, String description) throws IOException {
        Path dir = layer.resolve(name);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("SKILL.md"), """
                ---
                name: %s
                description: %s
                ---

                # %s

                正文 %s。
                """.formatted(name, description, name, name));
    }
}
