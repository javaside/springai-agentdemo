package io.github.javaside.springai.codetui.agent.skill;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ReloadableSkillTool：稳定代理 + {@code /reload} 触发的运行期热加载语义。
 *
 * <p>核心保证：<b>同一个 ToolCallback 实例</b>（名恒为 {@code Skill}）在 {@code reload()} 后
 * {@code getToolDefinition()} 现取到最新技能列表——正因每次请求 Spring AI 都重调 getToolDefinition()，
 * 故无需重建 ChatClient，运行中新增/删除 {@code SKILL.md} 经 {@code reload()} 即对模型可见。
 *
 * <p>用 {@link ReloadableSkillTool#forTest} 注入两个 {@code @TempDir} 隔离真实 {@code ~/.codetui/skills}。
 */
class ReloadableSkillToolTest {

    /** 从零起步：两层皆空时代理仍在（名 Skill、清单空、call 返回无技能提示），以支持「从零 /reload 出第一个技能」。 */
    @Test
    void emptyAtStart_toolStillPresent(@TempDir Path root, @TempDir Path userDir) {
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, userDir);

        assertEquals("Skill", tool.getToolDefinition().name(), "空技能时工具仍注册、名恒为 Skill");
        assertTrue(tool.skills().isEmpty(), "空技能时清单为空");
        assertNotNull(tool.call("{\"command\":\"nope\"}"), "空技能时 call 应返回无技能提示而非抛错");
    }

    /** 运行期新增技能 + reload：同一实例的 description 与 skills() 现取到新技能，call 能执行到它。 */
    @Test
    void addSkillThenReload_becomesVisible(@TempDir Path root, @TempDir Path userDir) throws IOException {
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, userDir);
        assertFalse(tool.getToolDefinition().description().contains("api-review"), "reload 前不应含新技能");

        writeSkill(root, "api-review", "审查 REST API 设计。");
        tool.reload();

        assertTrue(tool.getToolDefinition().description().contains("api-review"),
                "reload 后工具描述（<available_skills>）应含新技能名——模型据此才能调用");
        assertTrue(tool.skills().stream().anyMatch(s -> s.name().equals("api-review")), "skills() 应含新技能");
        String body = tool.call("{\"command\":\"api-review\"}");
        assertTrue(body.contains("测试技能正文"), "call 应执行到新技能、返回其正文");
    }

    /** 兼容目录同样吃热重载：运行中往 <root>/.agents/skills 丢技能 + reload 即对模型可见。 */
    @Test
    void compatDirSkillThenReload_becomesVisible(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir);
        assertFalse(tool.getToolDefinition().description().contains("seam-craft"), "reload 前不应含兼容目录技能");

        writeSkill(root, ".agents/skills", "seam-craft", "镜像仓库技能。");
        tool.reload();

        assertTrue(tool.getToolDefinition().description().contains("seam-craft"),
                "reload 后工具描述应含兼容目录技能名");
        assertEquals("项目·agents",
                tool.skills().stream().filter(s -> s.name().equals("seam-craft")).findFirst().orElseThrow().source(),
                "来源应标注项目·agents");
    }

    /** 运行期删除技能 + reload：清单回空，但工具实例仍在、名恒为 Skill（不会因清空而消失）。 */
    @Test
    void removeSkillThenReload_backToEmptyButToolRemains(@TempDir Path root, @TempDir Path userDir) throws IOException {
        writeSkill(root, "api-review", "审查 REST API 设计。");
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, userDir);
        assertFalse(tool.skills().isEmpty(), "初始应有一个技能");

        deleteRecursively(root.resolve(SkillCatalog.DIR_NAME).resolve("api-review"));
        tool.reload();

        assertTrue(tool.skills().isEmpty(), "删除后 reload 清单应回空");
        assertEquals("Skill", tool.getToolDefinition().name(), "清空后工具仍在、名恒为 Skill");
    }

    /**
     * 块标量修复（模型侧 <available_skills>）：库把 {@code description: >} 折叠块标量解析成裸
     * {@code ">"}，且 {@code Skill.toXml()} 会把 frontmatter 整个 map 逐条转成 {@code <k>v</k>}——
     * 续行里带冒号的文本会以幽灵元素（如 {@code <Mandatory entry point>…}）混进工具描述。
     * 代理的 getToolDefinition() 必须把损坏的 {@code <skill>} 块重建为 name+description，
     * 健康技能与模板其余部分不动。
     */
    @Test
    void foldedDescription_repairedInToolDescription(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeRawSkill(root, "hyperframes", """
                ---
                name: hyperframes
                description: >
                  Mandatory entry point: read this first for any request to make, create, edit,
                  animate, or render a video.
                ---

                正文。
                """);
        // hyperframes-audio 实际形态：首续行以冒号结尾 → 库里变成 key=整句、value=空 的幽灵元素
        writeRawSkill(root, "hyperframes-audio", """
                ---
                name: hyperframes-audio
                description: >
                  Use when audio already placed needs to be mixed:
                ---

                正文。
                """);
        writeSkill(root, "api-review", "审查 REST API 设计。");   // 健康技能共存，回归护栏

        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir);
        String desc = tool.getToolDefinition().description();

        assertTrue(desc.contains("<description>Mandatory entry point: read this first"),
                "折叠后的真实描述应进入 <available_skills>——模型靠它判断是否调用技能");
        assertTrue(desc.contains("<description>Use when audio already placed needs to be mixed:</description>"),
                "冒号结尾续行的折叠描述应完整写入");
        assertFalse(desc.contains("<description>>"), "不应残留裸块标量指示符当描述");
        assertFalse(desc.contains("<Mandatory entry point>"), "幽灵元素应随块重建一起消失");
        assertFalse(desc.contains("<Use when audio"), "整句幽灵元素应随块重建一起消失");
        assertTrue(desc.contains("api-review"), "健康技能块不受影响");
        assertTrue(desc.contains("<available_skills>"), "库模板结构应保留");
    }

    /** /skills 面板侧：代理 skills() 的描述也应是折叠后的真实文本。 */
    @Test
    void foldedDescription_visibleInSkillsList(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeRawSkill(root, "hyperframes", """
                ---
                name: hyperframes
                description: >
                  Mandatory entry point: read this first.
                ---

                正文。
                """);

        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir);

        assertEquals("Mandatory entry point: read this first.",
                tool.skills().stream().filter(s -> s.name().equals("hyperframes")).findFirst().orElseThrow()
                        .description(),
                "skills() 清单应为折叠后描述（/skills、/skill 面板数据源）");
    }

    /** 禁用：清单仍列出（enabled=false）、描述摘除、调用返回指路提示；其它技能不受影响。 */
    @Test
    void disabledSkill_leavesDescriptionAndCallReturnsHint(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeSkill(root, "api-review", "审查 REST API 设计。");
        writeSkill(root, "seam-craft", "接缝工艺。");
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir);

        SkillToggleResult r = tool.setDisabled("api-review", true);

        assertTrue(r.applied()); assertTrue(r.persisted());
        assertFalse(tool.skills().stream().filter(s -> s.name().equals("api-review")).findFirst().orElseThrow().enabled(),
                "禁用项应仍在清单里且 enabled=false");
        assertTrue(tool.isDisabled("api-review"));
        assertFalse(tool.getToolDefinition().description().contains("<name>api-review</name>"), "描述应摘除禁用项");
        assertTrue(tool.getToolDefinition().description().contains("<name>seam-craft</name>"), "其它技能不受影响");
        String body = tool.call("{\"command\":\"api-review\"}");
        assertTrue(body.contains("技能 api-review 已被用户禁用"), "调用禁用项应返回指路提示，实际：" + body);
        assertTrue(body.contains("不要重试"), "提示应明确让模型不要重试");
        assertTrue(tool.call("{\"command\":\"seam-craft\"}").contains("测试技能正文"), "启用项应仍可调用");
    }

    /** 再启用：描述与调用都恢复。 */
    @Test
    void reEnable_restores(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeSkill(root, "api-review", "审查 REST API 设计。");
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir);
        tool.setDisabled("api-review", true);

        SkillToggleResult r = tool.setDisabled("api-review", false);

        assertTrue(r.applied()); assertTrue(r.persisted());
        assertFalse(tool.isDisabled("api-review"));
        assertTrue(tool.getToolDefinition().description().contains("<name>api-review</name>"));
        assertTrue(tool.call("{\"command\":\"api-review\"}").contains("测试技能正文"));
    }

    /** 切到已是的状态：算已应用、无需落盘（不是失败）。 */
    @Test
    void toggleToSameState_isAppliedAndPersisted(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeSkill(root, "api-review", "审查 REST API 设计。");
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir);
        tool.setDisabled("api-review", true);

        SkillToggleResult r = tool.setDisabled("api-review", true);

        assertTrue(r.applied()); assertTrue(r.persisted());
    }

    /** 同态再切要重试落盘：上次写失败后，再切一次应把文件补上并如实报告，而不是误报「已持久化」。 */
    @Test
    void sameState_retriesSaveAfterEarlierFailure(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeSkill(root, "api-review", "审查 REST API 设计。");
        Path file = SkillEnablementStore.fileFor(root);
        Files.createDirectories(file);                       // 先把目标路径占成非空目录 → 首次落盘必失败
        Files.writeString(file.resolve("occupant"), "x");
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir, SkillEnablementStore.load(root));
        assertFalse(tool.setDisabled("api-review", true).persisted(), "前置：首次落盘失败，仅本次运行生效");
        Files.delete(file.resolve("occupant"));
        Files.delete(file);                                   // 障碍移除

        SkillToggleResult r = tool.setDisabled("api-review", true);   // 同态再切

        assertTrue(r.applied());
        assertTrue(r.persisted(), "同态切换应重试落盘并如实报告");
        assertTrue(Files.isRegularFile(file), "文件应已补上");
        assertEquals(Set.of("api-review"), SkillEnablementStore.load(root).disabled(), "补上的应是当前完整禁用集");
    }

    /**
     * 块标量修复 × 禁用：被禁用的恰是描述损坏（{@code description: >}）的技能时，修复表里有它的条目而工具描述里
     * 没有它的块——修复只替换命中的块，不得报错、不得伤及其它技能的块。钉住「按名修复」与「按名摘除」正交。
     */
    @Test
    void disabledFoldedSkill_leavesOtherBlocksIntact(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeRawSkill(homeDir, "hyperframes", """
                ---
                name: hyperframes
                description: >
                  Mandatory entry point: read this first.
                ---

                正文。
                """);
        writeSkill(root, "api-review", "审查 REST API 设计。");
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir);

        tool.setDisabled("hyperframes", true);

        String desc = tool.getToolDefinition().description();
        assertFalse(desc.contains("<name>hyperframes</name>"), "禁用项不得出现在描述里");
        assertTrue(desc.contains("<name>api-review</name>"), "健康技能的块不受影响");
        assertFalse(desc.contains("<description>>"), "不得残留裸块标量指示符");
        SkillInfo hf = tool.skills().stream().filter(s -> s.name().equals("hyperframes")).findFirst().orElseThrow();
        assertFalse(hf.enabled());
        assertEquals("Mandatory entry point: read this first.", hf.description(), "清单侧的折叠描述照旧修复");
    }

    /**
     * 全部禁用：代理仍在、名恒为 Skill，描述为空清单；调用提示区分「全部禁用」与「目录为空」。
     * 点名调某个禁用技能走代理拦截（按名指路），名字不在清单里才落到空 delegate 的「已全部禁用」提示。
     */
    @Test
    void allDisabled_toolRemainsWithDisabledHint(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeSkill(root, "api-review", "审查 REST API 设计。");
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir);

        tool.setDisabled("api-review", true);

        assertEquals("Skill", tool.getToolDefinition().name(), "代理始终注册");
        assertTrue(tool.getToolDefinition().description().contains("(当前无可用技能)"));
        String named = tool.call("{\"command\":\"api-review\"}");
        assertTrue(named.contains("已被用户禁用"), "点名调用禁用技能应按名指路，实际：" + named);
        assertFalse(named.contains("技能目录为空"), "不应把全部禁用说成目录为空");
        String unknown = tool.call("{\"command\":\"not-a-skill\"}");
        assertTrue(unknown.contains("已全部被禁用"), "空 delegate 的提示应说明是全部禁用，实际：" + unknown);
        assertFalse(unknown.contains("技能目录为空"), "不应把全部禁用说成目录为空");
    }

    /** 不在清单里的名字：不应用、store 不动、不落盘。 */
    @Test
    void unknownName_notApplied(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeSkill(root, "api-review", "审查 REST API 设计。");
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir, SkillEnablementStore.load(root));

        SkillToggleResult r = tool.setDisabled("ghost", true);

        assertFalse(r.applied()); assertFalse(r.persisted());
        assertTrue(Files.notExists(SkillEnablementStore.fileFor(root)), "未变更就不该写文件");
    }

    /** /reload 重扫后禁用集保持（禁用状态与目录内容是两回事）。 */
    @Test
    void reloadKeepsDisabledSet(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeSkill(root, "api-review", "审查 REST API 设计。");
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir);
        tool.setDisabled("api-review", true);

        writeSkill(root, "seam-craft", "接缝工艺。");
        tool.reload();

        assertTrue(tool.isDisabled("api-review"), "reload 不该复活已禁用的技能");
        assertTrue(tool.getToolDefinition().description().contains("<name>seam-craft</name>"), "新增技能照常可见");
    }

    /**
     * store 落盘 → 新实例读到同一状态（模拟重启）。走包级 forTest 注入真实 store 与假 home，不碰真实 {@code ~}
     * （生产构造只多一步 {@code SkillEnablementStore.load(projectRoot)} + 解析真实 home，均另有覆盖）。
     */
    @Test
    void storeBacked_persistsAcrossInstances(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeSkill(root, "persist-me", "验证落盘。");
        ReloadableSkillTool first = ReloadableSkillTool.forTest(root, homeDir, SkillEnablementStore.load(root));
        assertTrue(first.setDisabled("persist-me", true).persisted());
        assertTrue(Files.isRegularFile(SkillEnablementStore.fileFor(root)), "应写入 <root>/.codetui/skills.json");

        ReloadableSkillTool second = ReloadableSkillTool.forTest(root, homeDir, SkillEnablementStore.load(root));

        assertFalse(second.skills().stream().filter(s -> s.name().equals("persist-me")).findFirst().orElseThrow().enabled(),
                "新实例应从 skills.json 读到禁用态");
    }

    /** 在 {@code <base>/.codetui/skills/<name>/SKILL.md} 写一个技能（正文含可断言的标记文本）。 */
    private static void writeSkill(Path base, String name, String description) throws IOException {
        writeSkill(base, SkillCatalog.DIR_NAME, name, description);
    }

    /** 直接写整份 SKILL.md 原文，用于构造块标量等真实生态写法。 */
    private static void writeRawSkill(Path base, String name, String md) throws IOException {
        Path dir = base.resolve(SkillCatalog.DIR_NAME).resolve(name);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("SKILL.md"), md);
    }

    /** 在指定层目录（相对 base）写一个技能——兼容层与 codetui 层共用。 */
    private static void writeSkill(Path base, String dirName, String name, String description) throws IOException {
        Path dir = base.resolve(dirName).resolve(name);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("SKILL.md"), """
                ---
                name: %s
                description: %s
                ---

                # %s

                这是测试技能正文。
                """.formatted(name, description, name));
    }

    private static void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.delete(p);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
        }
    }
}
