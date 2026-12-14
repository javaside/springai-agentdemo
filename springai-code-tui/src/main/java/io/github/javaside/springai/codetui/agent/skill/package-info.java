/**
 * 技能域：{@code SkillCatalog}（发现六层技能目录：用户/项目 × codetui/claude/agents，去重出胜者表并按禁用集过滤）、
 * {@code SkillToolFactory}（从胜者表直接构建名为 {@code Skill} 的工具——不走库 Builder，理由见该类注释）、
 * {@code SkillInfo}（元数据，含启用态）、{@code ReloadableSkillTool}（实例恒定、内部可换的技能工具代理：热重载 +
 * 运行期启用/禁用）、{@code SkillEnablementStore}（禁用名单落盘 {@code <root>/.codetui/skills.json`}）、
 * {@code SkillToggleResult}（一次启停的结果，跨 UI↔agent 接缝）、{@code SkillFrontmatterRepair}（修复上游库不认
 * YAML 块标量导致的 description 损坏）。
 *
 * <p><b>依赖方向</b>：叶子级，零 agent 内部依赖。
 */
package io.github.javaside.springai.codetui.agent.skill;
