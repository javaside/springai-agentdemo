package io.github.javaside.springai.codetui.agent.skill;

/**
 * 一次技能启用 / 禁用切换的结果（跨 UI↔agent 接缝，同 {@code McpRegistry.ToggleResult} 先例）。
 *
 * @param applied   是否已应用：清单里有这个技能且状态已切换（切到已是的状态也算）。false = 名字不在当前清单，
 *                  什么都没变——UI 据此提示「未变更」而不是假装成功
 * @param persisted 是否已持久化到 {@code <root>/.codetui/skills.json}（或本无需落盘）。false 表示「仅本次运行生效」——
 *                  「用户以为记下了、其实没有」必须显眼，调用方须如实提示
 */
public record SkillToggleResult(boolean applied, boolean persisted) {
}
