package io.github.javaside.springai.codetui.agent.skill;

/**
 * SkillInfo —— 一个技能的 UI 友好元数据（name + description + 来源层标签 + 是否启用）。
 *
 * <p>刻意<b>不</b>让库的 {@code org.springaicommunity.agent.tools.SkillsTool.Skill} 泄漏进 UI 层，
 * 遵守本项目「Spring AI / 第三方类型不越过接缝」的纪律：{@code /skills} 面板只需要这四样。
 *
 * @param name        技能名（= SKILL.md frontmatter 的 name，唯一 id，模型按此名调用）
 * @param description 技能描述（= frontmatter 的 description，模型据此判断是否调用）
 * @param source      来源层标签：用户·claude / 用户·agents / 用户 / 项目·claude / 项目·agents / 项目（见 {@link SkillCatalog}）
 * @param enabled     是否启用：{@code /skills} 面板据此画 ✓/○。禁用项<b>仍在清单里</b>（这样才能再启用），
 *                    但不进 {@code Skill} 工具描述、不可调用（见 {@link SkillEnablementStore}）
 */
public record SkillInfo(String name, String description, String source, boolean enabled) {

    /** 旧调用方与测试桩的便捷构造：未指定即启用。 */
    public SkillInfo(String name, String description, String source) {
        this(name, description, source, true);
    }
}
