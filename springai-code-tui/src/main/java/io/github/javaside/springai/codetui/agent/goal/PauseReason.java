package io.github.javaside.springai.codetui.agent.goal;

/**
 * 进入 {@link GoalPhase#PAUSED} 的原因（终态原因见 {@link GoalPhase} 本身）。
 *
 * <p>熔断同时为真时原因唯一确定，优先级见 spec §7：STALLED &gt; ERROR &gt; EVALUATOR &gt; PROTOCOL。
 */
public enum PauseReason {

    /** 用户按 Esc（自动轮取消 / EVALUATING 中 / 倒计时中）。 */
    ESC,

    /** 连续 stalled 达阈值（PROGRESS=stalled 或本轮零工具调用）。 */
    STALLED,

    /** onError 连续失败达阈值。 */
    ERROR,

    /** 评估器调用异常（超时/抛错）连续达阈值。 */
    EVALUATOR,

    /** 评估器输出协议解析失败（无 VERDICT 行/非法取值）连续达阈值。 */
    PROTOCOL,

    /**
     * 用户 {@code /goal-pause}：与 {@link #ESC} 同为用户主动、仅来源不同；Esc 在此不升级
     * （命令面暂停的 goal 只能用 {@code /goal-stop} 放弃，spec §3.3）。
     */
    COMMAND,

    /**
     * 跨会话恢复落下的暂停态（spec §3.5「不自动续跑」）：仅 {@code restoreFrom} 设置；
     * 发普通消息不恢复——只认 {@code /goal-resume}（spec §3.4）。
     */
    RESTORED
}
