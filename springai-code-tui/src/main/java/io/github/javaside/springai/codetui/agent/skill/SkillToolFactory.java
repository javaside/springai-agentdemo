package io.github.javaside.springai.codetui.agent.skill;

import org.springaicommunity.agent.tools.SkillsTool;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * SkillToolFactory —— 从<b>已去重的技能表</b>直接构建名为 {@code Skill} 的 {@link ToolCallback}，绕过库 Builder。
 *
 * <p><b>为什么不走 {@code SkillsTool.builder()}</b>：Builder 只收「目录」，而 {@code Skills.loadDirectory} 是递归扫描，
 * 于是两条路都走不通：
 * <ul>
 *   <li>喂整层目录：库 {@code uniqueByName} 是<b>先注册者胜</b>，六层按用户层在前喂进去，同名技能的工具描述与调用
 *       都落到用户级，与清单（后勝ち）、「项目 &gt; 用户」相反；</li>
 *   <li>喂每个胜者自己的目录：递归会把该目录下子目录里的 {@code SKILL.md} 一并装回（嵌套布局下被禁用的子技能
 *       随父目录漏回工具），且每个技能要读两次盘。</li>
 * </ul>
 * 库 {@code Builder.build()} 的全部实质是 {@code FunctionToolCallback.builder("Skill", new SkillsFunction(map))
 * .description(TOOL_DESCRIPTION_TEMPLATE.formatted(skillsXml)).inputType(SkillsInput.class).build()}，
 * 其中只有模板是 private——这里照抄一份，{@code SkillToolFactoryTest} 用反射比对原件并断言产物与 Builder 逐字相等。
 *
 * <p>输入必须是<b>已按 name 去重、按优先级序</b>的技能（{@link SkillCatalog} 的胜者表），至少一个。
 */
final class SkillToolFactory {

    /**
     * 库 {@code SkillsTool.TOOL_DESCRIPTION_TEMPLATE}（spring-ai-agent-utils 0.14.0）的逐字副本。
     * 升级库时若 {@code SkillToolFactoryTest.templateMatchesUpstream} 变红，以库的新模板为准更新这里。
     */
    private static final String TOOL_DESCRIPTION_TEMPLATE = """
            Execute a skill within the main conversation

            <skills_instructions>
            When users ask you to perform tasks, check if any of the available skills below can help complete the task more effectively. Skills provide specialized capabilities and domain knowledge.

            How to use skills:
            - Invoke skills using this tool with the skill name only (no arguments)
            - When you invoke a skill, you will see <command-message>The "{name}" skill is loading</command-message>
            - The skill's prompt will expand and provide detailed instructions on how to complete the task

            NOTE: Response always starts start with the base directory of the skill execution environment. You can use this to retrieve additional files of call shell commands.
            Skill description follows after the base directory line.

            Important:
            - Only use skills listed in <available_skills> below
            - Do not invoke a skill that is already running
            </skills_instructions>

            <available_skills>
            %s
            </available_skills>
            """;

    private SkillToolFactory() {
    }

    /**
     * 照库 {@code Builder.build()} 同构：XML 由库 {@code Skill.toXml()} 生成、模板填 {@code <available_skills>}、
     * 入参类型仍是 {@code SkillsInput}，故模型侧与手动 {@code /skill} 路径看到的形态与原先完全一致（含 Base directory 前缀）。
     *
     * @param winners 已去重、按优先级序的技能，至少一个
     * @return 名恒为 {@code Skill} 的工具
     * @throws IllegalArgumentException 胜者表为空（调用方应改走空 delegate，而不是传空表）
     */
    static ToolCallback build(Collection<SkillsTool.Skill> winners) {
        if (winners.isEmpty()) {
            throw new IllegalArgumentException("至少需要一个技能才能构建 Skill 工具");
        }
        String skillsXml = winners.stream().map(SkillsTool.Skill::toXml).collect(Collectors.joining("\n"));
        Map<String, SkillsTool.Skill> byName = new LinkedHashMap<>();
        winners.forEach(s -> byName.put(s.name(), s));
        return FunctionToolCallback.builder("Skill", new SkillsTool.SkillsFunction(Map.copyOf(byName)))
                .description(TOOL_DESCRIPTION_TEMPLATE.formatted(skillsXml))
                .inputType(SkillsTool.SkillsInput.class)
                .build();
    }

    /** 仅供守卫测试比对模板副本是否仍与库原件一致。 */
    static String toolDescriptionTemplate() {
        return TOOL_DESCRIPTION_TEMPLATE;
    }
}
