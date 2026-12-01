package io.github.javaside.springai.codetui.agent.goal;

import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;

/**
 * goal 状态的<b>持久化快照</b>：挂在 {@code Session.metadata()["codetui.goal"]}（值为本 record 的 JSON），
 * 供跨会话恢复（{@code -c} / {@code /resume} / {@code /fork}）后 {@code restoreFrom} 重建。
 *
 * <p><b>为什么挂 metadata 而不进事件流</b>（spec §4.3）：事件流是 append-only、会进模型上下文、每次
 * 状态变化都得 CAS 中段插入且所有读历史处都要过滤；而 goal 状态是<b>快照不是事件</b>——要的是「当前
 * 是什么」，从事件倒推既脆又贵。metadata 随 {@code <sessionId>.json} 一起持久化，{@code -c} / resume /
 * fork 天然带上，且不在事件流里、模型看不见、无需任何过滤。
 *
 * <p><b>为什么 history 入盘</b>（spec §5.3）：滚动记录是评估器的输入素材；不入盘则恢复后第一次评估
 * 对重启前几轮一无所知，评估器输入断档。体积上限 ≈ 8 × 2000 字符，可接受。
 *
 * <p>与 {@link GoalStateSnapshot}（面板渲染用的锁内投影）分开：那个只含 UI 要显示的字段，这个是
 * 状态机<b>恢复所需的全部</b>（含四族熔断计数、账本、轨迹、滚动记录），两者消费方与时序都不同。
 *
 * @param v              快照格式版本；解析端按版本分诊（未知版本按缺失处理），这里只负责带上
 * @param condition      目标条件原文
 * @param phase          相位
 * @param pauseReason    进入 PAUSED 的原因；非 PAUSED 为 {@code null}
 * @param turnsUsed      已用自动轮次
 * @param stalledStreak  连续停滞轮数（熔断计数）
 * @param errorStreak    连续回合错误数（熔断计数）
 * @param evalFailures   评估器调用失败累计（熔断计数）
 * @param protocolFailures 评估器协议失败累计（熔断计数）
 * @param stateLedger    累积进度账本（评估器 STATE 行）
 * @param lastEvalReason 上一轮评估结论；{@code null}=首轮
 * @param lastSummary    终局摘要（达成/不可达原因等）
 * @param activatedAt    激活时刻
 * @param tokenSpent     本 goal 已消耗 token（相对 activate 基线的增量）
 * @param evalTraces     评估轨迹 ≤8 条（面板「最近轨迹」的持久化形态）
 * @param history        滚动轮记录 ≤8 条（评估器输入素材）
 */
public record GoalPersistentState(
        int v,
        String condition,
        GoalPhase phase,
        PauseReason pauseReason,
        int turnsUsed,
        int stalledStreak,
        int errorStreak,
        int evalFailures,
        int protocolFailures,
        String stateLedger,
        String lastEvalReason,
        String lastSummary,
        Instant activatedAt,
        long tokenSpent,
        List<GoalStateSnapshot.GoalEvalTrace> evalTraces,
        List<GoalTurnRecord> history) {

    /** {@code Session.metadata()} 下的键；goal 是该键唯一写方（metadata 整键覆盖）。 */
    public static final String METADATA_KEY = "codetui.goal";

    /** 当前快照格式版本。 */
    public static final int VERSION = 1;

    /** Jackson 3（同 {@code FileSessionRepository}）：record 与 {@link Instant} 直接可序列化，无需额外配置。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 序列化为 JSON（落盘用）。Jackson 3 的异常均为 unchecked，调用方按需兜底。 */
    public String toJson() {
        return MAPPER.writeValueAsString(this);
    }

    /**
     * 从 JSON 反序列化；坏 JSON 返回 {@code null}。<b>不校验版本</b>：未来版本与坏 JSON 的处置不同
     * （未知版本按 debug 分诊、坏 JSON 按 warn），由 {@code restoreFrom} 读到 {@code v} 后区分——
     * 这里若把版本门与解析门合在一起，两者就再也分不开了。
     */
    public static GoalPersistentState fromJson(String json) {
        try {
            return MAPPER.readValue(json, GoalPersistentState.class);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
