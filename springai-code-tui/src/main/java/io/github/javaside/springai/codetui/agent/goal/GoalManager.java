package io.github.javaside.springai.codetui.agent.goal;

import io.github.javaside.springai.codetui.agent.llm.EmptyStreamException;
import io.github.javaside.springai.codetui.agent.session.TokenUsageAccumulator;
import io.github.javaside.springai.codetui.ui.update.UiChangeListener;
import io.github.javaside.springai.codetui.ui.update.UiChangeSource;
import io.github.javaside.springai.codetui.ui.update.UiDirty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * /goal 自主循环的状态机核心：RUNNING / PAUSED(原因) / 六个终态，外加「代」（epoch）防陈旧。
 *
 * <p><b>转移表</b>：
 * <ul>
 *   <li>{@link #activate}：任意态（含终态）→ RUNNING，换代（epoch 递增使旧代在途评估/回调作废），
 *       并置首轮自动轮 pending；空白或超 4000 字符抛 {@link IllegalArgumentException}（View 预判转
 *       notice，不静默截断用户意图）；</li>
 *   <li>{@link #pauseByEsc}：RUNNING→PAUSED(ESC)（第一级，清 pending/gapDeadline）；
 *       PAUSED(ESC)→CANCELLED（第二级）；PAUSED 非 ESC（含 COMMAND/RESTORED/熔断）不升级（spec §3.3）；</li>
 *   <li>{@link #pauseByCommand}：RUNNING→PAUSED(COMMAND)（清 pending/gapDeadline）；其余相态 no-op；</li>
 *   <li>{@link #pause}/{@link #terminate}（包内）：RUNNING→PAUSED(原因) / 活动态→终态
 *       （均清 pending/gapDeadline）；</li>
 *   <li>{@link #resume}：PAUSED(任一原因，含 RESTORED)→RUNNING，四族熔断计数清零并置下一自动轮 pending
 *       （无倒计时，决策点复检照旧）；其余相态 no-op（spec §3.4）；</li>
 *   <li>{@link #reset}：任意态→INACTIVE，换代（旧代回调作废），清 pending/deadline/evalInFlight/
 *       pauseReason/condition 及轮次/计数/滚动记录/轨迹/账本等全部 goal 字段；<b>不落盘</b>——供
 *       {@code switchContext} 换会话前调用，旧会话快照原样保留（spec §3.5）；</li>
 *   <li>{@link #restoreFrom}：读目标会话 metadata 的快照（{@code captureLocked} 的反向）。非终态快照
 *       （RUNNING / PAUSED 不论原因）→ PAUSED(RESTORED)——不自动续跑，只认 {@code /goal-resume}；终态原样；
 *       坏快照/无键 → 零变更。换代、清 pending/deadline/evalInFlight，token 预算结转（spec §3.5 / §5.4）；</li>
 *   <li>{@link #onUserDispatch}：PAUSED 非 RESTORED→RUNNING 并重置熔断计数；<b>不置 pending</b>——
 *       用户轮结束后先评估该轮（评估输入含插话原文），verdict 再决定下一自动轮（spec §5.2）；
 *       PAUSED(RESTORED) 例外：只推进 dispatchSerial、不回 RUNNING、不清计数（spec §3.4）；</li>
 *   <li><b>终态单调</b>：{@link #onVerdict} / {@link #onTurnError} 等一切迟到事件在
 *       {@code phase().isTerminal()} 时 no-op；{@link #clear} 是用户命令、可从任意非 INACTIVE
 *       相态转 CLEARED。</li>
 * </ul>
 *
 * <p><b>锁纪律</b>（照 {@code Interjections} 先例）：状态字段全部在 {@code synchronized(this)}
 * 内读写；锁内只改数据并经 {@link #changed} 推进版本，<b>锁外</b>才经 {@link #publish} 调
 * listener（UI 醒来要回读本对象的 synchronized 快照，锁内通知等于邀请死锁）；真实变化恰好记账
 * 一次，no-op 不推进版本；listener 抛出的 {@link RuntimeException} 被隔离成日志。listener 之后
 * <b>同步落盘</b>（{@link #persistIfBound}，spec §5.3）：IO 同样不进本类监视器，取快照 → 写盘由独立的
 * {@link #persistLock} 串行（锁序 persistLock → this，别处不存在反向持锁），INACTIVE 一律不写不删键。
 *
 * <p><b>熔断矩阵</b>（spec §7 同时为真时原因唯一：STALLED &gt; ERROR &gt; EVALUATOR &gt; PROTOCOL）：
 * 四族独立计数——UNSATISFIED 停滞判定（PROGRESS=stalled <b>或本轮零工具调用</b>，后者是
 * {@link #recordTurnMaterial} 锁存的机器信号）与协议失败同入 {@code stalledStreak}，达 {@code stalledLimit}
 * → PAUSED(STALLED)；{@link #onTurnError} 非豁免根因连续达 {@code errorRetry+1} → PAUSED(ERROR)；
 * {@link #onEvaluationFailure} 达 {@code evalFailLimit} → PAUSED(EVALUATOR)；{@link #onProtocolFailure}
 * 达 {@code protocolFailLimit} → PAUSED(PROTOCOL)。用户插话（{@link #onUserDispatch}）重置全部计数。
 * 预算/轮数是<b>软超限</b>：只在决策点清算——{@link #takeAutoTurn}（发轮前）与 {@link #beginEvaluation}
 * （评估启动前）两处，均预算优先于轮数；在飞轮放行到轮末、在飞评估放行到回调。
 *
 * <p><b>评估「回调即终点」</b>：{@link #beginEvaluation} CAS 置在飞并锁存 {@code dispatchSerial}；
 * onVerdict / onEvaluationFailure / onProtocolFailure 三回调：旧代迟到或终态 → 完全 no-op（不动
 * 当前代标志）；epoch 相符即自清在飞标志（无独立 endEvaluation），但 <b>phase≠RUNNING</b>
 * （PAUSED/INACTIVE——spec §3.3「在途评估不硬中断」，Esc/熔断暂停后的迟到判定一律丢弃，不得
 * terminate/pause 改判）或 <b>serial 不符</b>（评估在飞期间用户插话——spec §5.2「挂起 verdict
 * 单槽」：插话改变上下文，旧判断过期）则丢弃判定、只清标志，让恢复 RUNNING 后的下一空闲批重评。
 *
 * <p><b>滚动记录与评估素材</b>（spec §4）：{@link #recordTurnMaterial} 锁内落 ≤8 条 FIFO 轮记录
 * （agent 末文本经 {@link GoalText#tail} 2000 字符码点安全截断、含用户插话原文，activate 换代清空），
 * {@link #buildEvaluationInput} 锁内一次性取齐评估器输入；自动轮 prompt（spec §4.1）语言跟随条件
 * （含 CJK → 中文模板，否则英文模板），携带上一轮评估结论（首轮「（首轮）」）与累积进度账本
 * （空「（尚无）」）。
 */
public final class GoalManager implements UiChangeSource {

    private static final Logger log = LoggerFactory.getLogger(GoalManager.class);

    /** activate 条件的最大长度；超出拒绝而非静默截断。 */
    static final int MAX_CONDITION_LENGTH = 4000;

    /** 滚动记录上限：评估器只见最近 8 轮（spec §4 FIFO）。 */
    static final int MAX_HISTORY = 8;

    /** 评估轨迹上限（recentTraces 投影，spec §3.4 面板「最近轨迹」行数）。 */
    static final int MAX_TRACES = 8;

    /** 评估结论落库 CAS 重试上限：3 次均遇并发写入则放弃（标记丢失良性，绝不覆盖他人写入）。 */
    private static final int CAS_RETRIES = 3;

    /** agent 末文本入滚动记录的尾部截断预算（字符）；{@link GoalText#tail} 码点对齐不劈代理对。 */
    static final int ASSISTANT_TAIL_CHARS = 2000;

    /** prompt 语言判定：条件含 CJK 统一表意文字 → 中文模板，否则英文模板（spec §4.1）。 */
    private static final Pattern CJK = Pattern.compile("[\\u4e00-\\u9fff]");

    private final GoalConfig config;
    /** 会话级 token 累加器；可 null=预算永不清算。 */
    private final TokenUsageAccumulator usage;
    /** 倒计时 deadline 的生成与判定统一走表（测试拨表用；生产 {@link Clock#systemDefaultZone()}）。 */
    private final Clock clock;

    // ── 变化通知（照 Interjections：锁内 changed()、锁外 publish、no-op 不推版本） ──
    private volatile UiChangeListener uiChangeListener = UiChangeListener.noop();
    /** 单调递增的状态版本。仅诊断用，不参与任何跨 source 比较。 */
    private final AtomicLong uiVersion = new AtomicLong();
    /** goal 代号发源器；activate 一次 +1。 */
    private final AtomicLong goalIds = new AtomicLong();
    /**
     * 落盘串行锁：把 {@link #persistIfBound} 的「取快照 → 写盘」整体串行，<b>锁序 persistLock → this</b>
     * （别处不存在反向持锁）。没有它，评估线程取了旧快照（turnsUsed=1）在 IO 上慢半拍，UI 线程取新
     * 快照（turnsUsed=2）先写完，旧快照再落盘就把新状态盖回去（spec §5.3 线程契约）。独立于 {@code this}：
     * IO 绝不进本类监视器，而快照又必须在 {@code this} 内取——只能再要一把在外层的锁。
     */
    private final Object persistLock = new Object();

    // 以下全部在 synchronized(this) 内读写
    private GoalPhase phase = GoalPhase.INACTIVE;
    private PauseReason pauseReason;
    private String condition;
    /** 当前 goal 的代；旧代在途评估/回调按 epoch 不符丢弃。 */
    private long epoch;
    private int turnsUsed;
    /** activate 时的 token 基线快照（预算只对增量计账）。 */
    private long basePromptTokens, baseCompletionTokens;
    /**
     * 跨会话恢复结转的已花 token（spec §5.4）：{@code TokenUsageAccumulator} 是进程内 LongAdder，重启归零，
     * 恢复后光靠「当前值 − 基线」只能算出重启之后的增量，重启前烧掉的预算凭空消失——所以把快照里的
     * {@code tokenSpent} 原样背进来，{@link #spentLocked} 返回 {@code carriedSpent + Δ}。
     * {@link #activate}/{@link #reset} 经 {@link #clearGoalFieldsLocked} 清零（新 goal 不背旧账）。
     */
    private long carriedSpent;
    /** 熔断计数（四族独立）：stalled（协议失败同账）/ turn 错误 / 评估失败 / 协议失败，达限 → PAUSED(对应原因)。 */
    private int stalledStreak, errorStreak, evalFailures, protocolFailures;
    /** 对话边界序号：onUserDispatch / takeAutoTurn 各 +1——语义=「评估输入所见的最后对话边界」。 */
    private long dispatchSerial;
    /** {@link #beginEvaluation} 置位时锁存的 {@link #dispatchSerial}；回调比对以识别评估在飞期间的插话。 */
    private long evalSerialLatch;
    /** 评估在飞标志（CAS 置位；同代回调即终点自清，activate 换代复位）。 */
    private boolean evalInFlight;
    private boolean autoTurnPending;
    private Long gapDeadlineEpochMs;
    private Instant activatedAt;
    /** 滚动轮记录（≤{@link #MAX_HISTORY} 条 FIFO，Task 5）：评估素材「最近几轮」最小快照；锁内读写。 */
    private final Deque<GoalTurnRecord> history = new ArrayDeque<>();
    /**
     * 评估轨迹（≤{@link #MAX_TRACES} 条 FIFO）：onVerdict <b>放行</b>时按评估发生的轮次入账
     * （{@code snapshot()} 的 recentTraces 投影源，goal 面板「最近轨迹」）。与 {@link #history} 分账——
     * 滚动记录是<b>评估器的输入素材</b>（落记录先于评估、内容是轮内发生了什么），轨迹是<b>评估器的
     * 输出结论</b>（含终局 verdict），两者时序与消费方都不同。锁内读写；activate 换代清空。
     */
    private final Deque<GoalStateSnapshot.GoalEvalTrace> evalTraces = new ArrayDeque<>();
    /** 上一轮评估结论（onVerdict 放行时更新；{@code null}=首轮，prompt 写「（首轮）」）。 */
    private String lastEvalReason;
    private String stateLedger = "";
    private String lastSummary = "";

    /**
     * 评估结论落库接线（Task 9 由 CodingAgent 两段式调用；service/repository 或 sessionId 任一缺失时
     * 评估结论不落库——repository 缺失时<b>中段插入无从写回</b>，静默跳过而非退回尾部追加）。
     */
    private volatile SessionService sessionService;
    private volatile io.github.javaside.springai.codetui.agent.session.HistoryRewritingRepository sessionRepository;
    private volatile Supplier<String> sessionIdSupplier;

    /** 生产构造。 */
    public GoalManager(GoalConfig config, TokenUsageAccumulator usage) {
        this(config, usage, Clock.systemDefaultZone());
    }

    /** 包内构造：测试拨表用，deadline 判定统一走注入时钟。 */
    GoalManager(GoalConfig config, TokenUsageAccumulator usage, Clock clock) {
        this.config = Objects.requireNonNull(config, "config");
        this.usage = usage;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    // ── 变化通知（见类注释「锁纪律」） ──────────────────────────────────

    /** 记录一次有效变化并推进版本。<b>必须在持有本类监视器时调用</b>（版本与状态同序）。 */
    private long changed() {
        return uiVersion.incrementAndGet();
    }

    /**
     * 锁外发布变化：0 直接丢弃（no-op 路径根本不记账）；listener 异常只记日志。
     *
     * <p>listener 通知完<b>之后</b>同步落盘（spec §5.3 线程契约）：每一次真实状态变化都写，跑在调用方
     * 线程（UI / 评估 / reactive），不引入写线程——免掉 {@code /exit} 时 {@code System.exit} 紧跟
     * {@code view.run()} 还得等 flush 的问题。放在 listener 之后：UI 醒来要回读本对象状态，先让它看到
     * 一致视图；落盘失败只 warn、不影响状态机，顺序上也不该挡 UI。快照在 {@link #persistIfBound}
     * 落盘时刻锁内<b>现取</b>（不是变更时取），持锁等待期间的后续变化不会被旧快照盖掉。
     */
    private void publish(long version) {
        if (version <= 0) return;
        try {
            uiChangeListener.onUiChanged(UiDirty.VIEW | UiDirty.CONTROL);
        } catch (RuntimeException e) {
            log.warn("UI change listener failed at goal version {}", version, e);
        }
        persistIfBound();
    }

    @Override
    public void setUiChangeListener(UiChangeListener listener) {
        uiChangeListener = listener == null ? UiChangeListener.noop() : listener;
    }

    @Override
    public long uiVersion() {
        return uiVersion.get();
    }

    // ── 状态机：激活 / 清空 ────────────────────────────────────────────

    /**
     * 设定/替换目标：任意相态（含终态）→ RUNNING，epoch 递增使旧代在途评估作废，并置首轮
     * 自动轮 pending。空白或超 4000 字符抛 {@link IllegalArgumentException}、状态零变更。
     */
    public void activate(String condition) {
        if (condition == null || condition.isBlank()) throw new IllegalArgumentException("goal 条件为空");
        if (condition.length() > MAX_CONDITION_LENGTH) {
            throw new IllegalArgumentException("goal 条件超 4000 字符（当前 " + condition.length() + "）");
        }
        long version;
        long epochForLog;
        synchronized (this) {
            this.condition = condition;
            this.epoch = goalIds.incrementAndGet();
            this.phase = GoalPhase.RUNNING;
            this.pauseReason = null;
            clearGoalFieldsLocked();      // 换代即清：新 goal 不见旧滚动记录/轨迹、不背旧账；首轮 prompt 写「（首轮）」
            var snap = usage == null ? null : usage.snapshot();
            this.basePromptTokens = snap == null ? 0 : snap.promptTokens();
            this.baseCompletionTokens = snap == null ? 0 : snap.completionTokens();
            this.autoTurnPending = true;      // 首轮
            this.gapDeadlineEpochMs = null;
            this.evalInFlight = false;        // 旧 goal 在途评估按 epoch 丢弃
            this.activatedAt = Instant.now(clock);
            epochForLog = this.epoch;         // 锁内捕获：锁外读字段会与下一次 activate 换代竞态（M3）
            version = changed();
        }
        publish(version);
        log.info("goal 已激活（epoch={}，maxTurns={}，预算={}）：{}", epochForLog, GoalText.limitText(config.maxTurns()),
                config.tokenBudget() > 0 ? config.tokenBudget() : "关闭", condition);
    }

    /** 清空为 {@link GoalPhase#CLEARED} 终态；INACTIVE（以及已 CLEARED）时 no-op。 */
    public void clear(String via) {
        long version;
        synchronized (this) {
            if (phase == GoalPhase.INACTIVE || phase == GoalPhase.CLEARED) return;
            terminateLocked(GoalPhase.CLEARED);
            version = changed();
        }
        publish(version);
        log.info("goal 已清空（via={}）", via);
    }

    // ── 状态机：暂停 / 恢复 / 终态 ─────────────────────────────────────

    /**
     * Esc 两级语义：RUNNING（自动轮在飞/评估中/倒计时中）→ PAUSED(ESC)（第一级，取消待发轮）；
     * PAUSED(ESC) → CANCELLED（第二级）。PAUSED 非 ESC 不升级、INACTIVE/终态 no-op。
     */
    public void pauseByEsc() {
        long version;
        synchronized (this) {
            if (phase == GoalPhase.RUNNING) {
                pauseLocked(PauseReason.ESC);
                version = changed();
            } else if (phase == GoalPhase.PAUSED && pauseReason == PauseReason.ESC) {
                terminateLocked(GoalPhase.CANCELLED);
                version = changed();
            } else {
                return;                       // 迟到事件：no-op 不推版本
            }
        }
        publish(version);
    }

    /**
     * {@code /goal-pause}：RUNNING→PAUSED(COMMAND)，取消待发轮与倒计时；其余相态（INACTIVE/终态/
     * 已 PAUSED）no-op 不推版本。与 {@link #pauseByEsc} 第一级同机制，仅原因记 COMMAND——故 Esc
     * 在此不升级，放弃须显式 {@code /goal-stop}（spec §3.3）。直接走包内 {@link #pause}：守卫与清场
     * 只保留那一个执行点，不逐字复刻一份（两份同体迟早漂移）。
     */
    public void pauseByCommand() {
        pause(PauseReason.COMMAND);
    }

    /**
     * {@code /goal-resume}：PAUSED(任一原因，含跨会话恢复的 RESTORED)→RUNNING，四族熔断计数清零
     * （用户按了恢复就是介入，与发消息同待遇）。<b>置 pending 而非直接 dispatch</b>：派发只在 UI 线程
     * 空闲批（红线不变），与 {@link #activate} 首轮同机制——{@link #takeAutoTurn} 的预算/轮数决策点
     * 复检天然复用（恢复时轮数已满 → MAX_TURNS，spec §3.4）。无倒计时：下一空闲批即发。
     * 其余相态（INACTIVE/RUNNING/终态）no-op 不推版本。
     */
    public void resume() {
        long version;
        synchronized (this) {
            if (phase != GoalPhase.PAUSED) return;
            phase = GoalPhase.RUNNING;
            pauseReason = null;
            stalledStreak = errorStreak = evalFailures = protocolFailures = 0;
            autoTurnPending = true;
            gapDeadlineEpochMs = null;
            version = changed();
        }
        publish(version);
    }

    /**
     * 换会话前回到 INACTIVE：有 goal（phase≠INACTIVE）时清 condition/pauseReason/pending/deadline/evalInFlight 并换代
     * （旧代在途评估的迟到回调按 epoch 作废）；已 INACTIVE 时 no-op（见下）。<b>不落盘</b>（Task 2 兑现）：旧会话的快照须原样保留
     * ——它可能正 PAUSED 等着 {@code /goal-resume} 回来恢复，这里若写 CLEARED 会把它抹掉（spec §3.5）。
     *
     * <p>轮次/四族计数/滚动记录/轨迹/账本等其余 goal 字段<b>一并清零</b>：INACTIVE 下它们本不该
     * 有意义，留着只会让 {@code snapshot()}/{@code captureLocked()} 在「无 goal」时吐出旧 goal 的
     * 残影——不该靠「后面总有人会覆写」活着，回到 INACTIVE 就是一个干净的 INACTIVE。
     * INFO 日志只在原本有 goal（phase≠INACTIVE）时打：换会话会无条件调到这里，无 goal 的会话是常态，
     * 此时并没有「旧会话快照」可保留，刷出来只会失真。
     *
     * <p><b>已 INACTIVE 时直接返回</b>（终审 Minor #4）：不推版本、不 publish、不打日志——与本类「no-op 不推版本」
     * 口径（{@link #pauseByCommand} / {@link #resume} / {@link #onUserDispatch}）一致。{@code /clear} 与 {@code /resume}
     * 到无 goal 的会话是常态路径，修前每次都白推一版、白唤醒一次 UI。可以早返回而不漏清理，是因为 INACTIVE
     * 只有两处来路——初态、与本方法从非 INACTIVE 清过来——两处字段都已是干净的；{@link #restoreFrom} 对 INACTIVE
     * 快照在分诊阶段就拒收，不会经 {@link #applyLocked} 带进脏字段。
     */
    public void reset() {
        long version;
        synchronized (this) {
            if (phase == GoalPhase.INACTIVE) return;   // 锁内判：锁外读字段会与并发 activate 竞态
            phase = GoalPhase.INACTIVE;
            pauseReason = null;
            condition = null;
            autoTurnPending = false;
            gapDeadlineEpochMs = null;
            evalInFlight = false;
            clearGoalFieldsLocked();      // INACTIVE 不留旧 goal 残影（见方法注释）
            activatedAt = null;
            epoch = goalIds.incrementAndGet();
            version = changed();
        }
        publish(version);
        log.info("goal 已重置（换会话），旧会话快照保留");
    }

    /**
     * 锁内清零 goal 的数据字段：轮次、四族熔断计数、滚动记录、评估轨迹、上一轮结论、账本、终局摘要、
     * 结转的已花 token（恢复带来的旧账只属于那个 goal）。须持有监视器。{@link #activate}（换代即清）与
     * {@link #reset}（回 INACTIVE）共用这一份——两处各写一遍迟早漂移（新增一个数据字段时漏清一处，
     * 就是「无 goal 却有残影」）。相位/pauseReason/pending/deadline/evalInFlight/activatedAt 这些状态机
     * 控制位不在此列：pending 与 activatedAt 两处取值不同，须由调用方各自置值。
     */
    private void clearGoalFieldsLocked() {
        turnsUsed = 0;
        stalledStreak = errorStreak = evalFailures = protocolFailures = 0;
        history.clear();
        evalTraces.clear();
        lastEvalReason = null;
        stateLedger = "";
        lastSummary = "";
        carriedSpent = 0;
    }

    /** 熔断暂停（包内）：RUNNING→PAUSED(reason)，取消待发轮与倒计时；其余相态 no-op。 */
    void pause(PauseReason reason) {
        Objects.requireNonNull(reason, "reason");
        long version;
        synchronized (this) {
            if (phase != GoalPhase.RUNNING) return;
            pauseLocked(reason);
            version = changed();
        }
        publish(version);
    }

    /** 进入终态（包内）：只有非 INACTIVE 的非终态相态可转；终态单调、迟到调用 no-op。 */
    void terminate(GoalPhase terminal) {
        Objects.requireNonNull(terminal, "terminal");
        long version;
        synchronized (this) {
            if (phase == GoalPhase.INACTIVE || phase.isTerminal()) return;
            terminateLocked(terminal);
            version = changed();
        }
        publish(version);
    }

    /** 锁内暂停：清 autoTurnPending/gapDeadline（待发轮取消、倒计时作废）。须持有监视器。 */
    private void pauseLocked(PauseReason reason) {
        phase = GoalPhase.PAUSED;
        pauseReason = reason;
        autoTurnPending = false;
        gapDeadlineEpochMs = null;
    }

    /** 锁内终态：终态单调的单一执行点。须持有监视器；重复调用自然 no-op。 */
    private void terminateLocked(GoalPhase terminal) {
        if (phase == GoalPhase.INACTIVE || phase.isTerminal()) return;
        phase = Objects.requireNonNull(terminal);
        pauseReason = null;
        autoTurnPending = false;
        gapDeadlineEpochMs = null;
        evalInFlight = false;
    }

    /**
     * 用户派发了一轮对话。<b>推进 dispatchSerial</b>（一次轮对话一次变化），PAUSED（RESTORED 除外，见下）
     * →RUNNING 并<b>重置全部熔断计数</b>（插话打断连击）；并清 autoTurnPending/gapDeadline——用户插话使挂起
     * 的自动轮与旧 verdict 作废（spec §5.2「挂起 verdict 单槽」），serial+1 同时使在飞评估的锁存
     * serial 过期（其迟到判定将被丢弃、在飞标志由该回调自清）。<b>不置 pending</b>：用户轮结束后
     * goal 槽照常发起评估（评估输入含该轮插话原文），verdict 再决定下一自动轮。INACTIVE/终态 no-op。
     *
     * <p><b>PAUSED(RESTORED) 例外</b>（spec §3.4）：跨会话恢复出的 goal 只认 {@code /goal-resume}，
     * 普通消息只推进 dispatchSerial、不回 RUNNING、不清计数——否则 {@code -c} 回来随口一句
     * 「先看下 git status」，这轮结束即评估 → 自动轮 → 循环悄悄重启，正是要避免的。
     */
    public void onUserDispatch() {
        long version = 0;
        synchronized (this) {
            if (phase == GoalPhase.INACTIVE || phase.isTerminal()) return;
            dispatchSerial++;                 // 对话边界推进：使先前锁存的评估 serial 过期
            if (phase == GoalPhase.PAUSED && pauseReason == PauseReason.RESTORED) return;
            boolean real = false;
            if (phase == GoalPhase.PAUSED) {
                phase = GoalPhase.RUNNING;
                pauseReason = null;
                real = true;
            }
            if (stalledStreak != 0 || errorStreak != 0 || evalFailures != 0 || protocolFailures != 0) {
                stalledStreak = errorStreak = evalFailures = protocolFailures = 0;   // 插话打断熔断连击
                real = true;
            }
            if (autoTurnPending || gapDeadlineEpochMs != null) {
                autoTurnPending = false;
                gapDeadlineEpochMs = null;
                real = true;
            }
            if (real) version = changed();
        }
        publish(version);
    }

    // ── 评估在飞 / verdict 入口 ────────────────────────────────────────

    /**
     * CAS 置评估在飞：仅 RUNNING 且无在飞评估且无待发自动轮时置位并返回当前 epoch
     * （有待发轮时先发轮、不评估）；否则 -1，状态零变更。置位同时<b>锁存当前
     * {@code dispatchSerial}</b>——三回调以「epoch + 该锁存值」双校验识别评估输入是否过期。
     *
     * <p><b>预算决策点（spec §7「评估启动前」，M7）</b>：置位前先判 {@link #budgetExceeded}——
     * 超限即 {@code terminateLocked(BUDGET_EXCEEDED)} 并返回 -1（不评估），优先级序与
     * {@link #takeAutoTurn} 一致：预算 &gt; 轮数。在飞评估不受此点影响（回调照常处理到门）。
     *
     * <p>终点：同代回调（onVerdict / onEvaluationFailure / onProtocolFailure）自清在飞标志
     * （「回调即终点」），activate 换代复位，终态清零——无独立 endEvaluation。
     */
    public long beginEvaluation() {
        long version;
        long captured;
        synchronized (this) {
            if (phase != GoalPhase.RUNNING || evalInFlight || autoTurnPending) return -1;
            if (budgetExceededLocked()) {
                terminateLocked(GoalPhase.BUDGET_EXCEEDED);   // 评估启动前清算：不再烧一次评估调用
                captured = -1;
            } else {
                evalInFlight = true;
                evalSerialLatch = dispatchSerial;   // 锁存评估输入所见的对话边界
                captured = this.epoch;        // 锁内捕获：锁外读会与 activate 换代竞态，放行陈旧 verdict
            }
            version = changed();
        }
        publish(version);
        return captured;
    }

    /** 评估是否在飞（锁内读；goal 槽防重复发起）。 */
    public boolean evaluationInFlight() {
        synchronized (this) {
            return evalInFlight;
        }
    }

    /**
     * 评估器判定入口。门：旧代迟到（epoch 不符）或终态单调 → 完全 no-op（不动当前代标志）；
     * epoch 相符即自清在飞标志（回调即终点），但 <b>phase≠RUNNING</b>（PAUSED/INACTIVE，spec §3.3
     * 「在途评估不硬中断」：如 Esc 暂停后迟到的 SATISFIED 不得 terminate）或 <b>serial 不符</b>
     * （评估在飞期间用户插话/自动轮派发，spec §5.2「挂起 verdict 单槽」：插话改变上下文，旧判断
     * 过期）则丢弃判定、只清标志（好让恢复 RUNNING 后的下一空闲批重评）。放行后：SATISFIED/IMPOSSIBLE
     * → 终态并记摘要；
     * UNSATISFIED → stalled 计数（达 {@code stalledLimit} → PAUSED(STALLED)，不置 pending）、
     * 否则恒置下一自动轮 pending 与 gap 倒计时——绝不允许「pending=false 等 deadline 叫醒」
     * 的断流形态。
     *
     * <p><b>放行路径的两条出账</b>（只对真正生效的判定；丢弃的 verdict 不落账）：
     * 评估轨迹入 {@link #evalTraces}（锁内）；评估结论落库 {@link #appendEvaluationEvent}
     * （锁外，失败只记日志不影响评估主流程）。
     */
    public void onVerdict(long epoch, GoalVerdict verdict) {
        Objects.requireNonNull(verdict, "verdict");
        long version = 0;
        String appliedVerdictLine = null;      // 非 null = 放行（落库在锁外做，IO 不进监视器）
        String appliedReason = null;
        synchronized (this) {
            if (epoch != this.epoch || phase.isTerminal()) return;   // 旧代迟到/终态：完全 no-op
            boolean wasInFlight = evalInFlight;
            evalInFlight = false;             // 回调即终点（同代即清，PAUSED/serial 过期同样清）
            if (phase != GoalPhase.RUNNING || dispatchSerial != evalSerialLatch) {
                // PAUSED/INACTIVE（spec §3.3 迟到判定不硬中断）或评估期间发生对话边界（§5.2）：
                // 判定过期，丢弃但清标志放行恢复后重评
                if (wasInFlight) version = changed();
            } else {
                evalTraces.addLast(new GoalStateSnapshot.GoalEvalTrace(
                        turnsUsed, verdict.outcome().name(), verdict.reason()));
                while (evalTraces.size() > MAX_TRACES) evalTraces.pollFirst();
                appliedVerdictLine = verdict.outcome().name();
                appliedReason = verdict.reason();
                switch (verdict.outcome()) {
                    case SATISFIED -> {
                        lastSummary = verdict.reason();
                        terminateLocked(GoalPhase.SATISFIED);
                        version = changed();
                    }
                    case IMPOSSIBLE -> {
                        lastSummary = verdict.reason();
                        terminateLocked(GoalPhase.IMPOSSIBLE);
                        version = changed();
                    }
                    case UNSATISFIED -> {
                        // spec §7 停滞口径：PROGRESS=stalled 或本轮零工具调用（机器信号）——
                        // 评估器说 advancing 但一轮一个工具都没碰，同样算停滞（PauseReason.STALLED 的 javadoc 承诺）。
                        // 机器信号读最近一条滚动记录：无素材（未 recordTurnMaterial）= 无信号，不误伤。
                        boolean stalledSignal = verdict.stalled() || zeroToolCallsLastTurnLocked();
                        stalledStreak = stalledSignal ? stalledStreak + 1 : 0;
                        if (verdict.stateLedger() != null) stateLedger = verdict.stateLedger();
                        lastEvalReason = verdict.reason();   // 下一自动轮 prompt 的「上一轮结论」
                        if (stalledStreak >= config.stalledLimit()) {
                            pauseLocked(PauseReason.STALLED);   // 熔断即断流：不置 pending/deadline
                        } else {
                            autoTurnPending = true;
                            gapDeadlineEpochMs = config.turnGapSeconds() > 0
                                    ? clock.millis() + config.turnGapSeconds() * 1000L : null;
                        }
                        version = changed();
                    }
                }
            }
        }
        publish(version);
        if (appliedVerdictLine != null) {
            appendEvaluationEvent(appliedVerdictLine, appliedReason);   // 锁外：落库失败不伤主流程
        }
    }

    /**
     * 评估器调用失败入口（超时/抛错同归此）。门同 {@link #onVerdict}（epoch + phase + serial）；放行后
     * {@code evalFailures+1}，达 {@code evalFailLimit} → PAUSED(EVALUATOR)。
     */
    public void onEvaluationFailure(long epoch, Throwable cause) {
        long version = 0;
        synchronized (this) {
            if (epoch != this.epoch || phase.isTerminal()) return;   // 旧代迟到/终态：完全 no-op
            boolean wasInFlight = evalInFlight;
            evalInFlight = false;             // 回调即终点（同代即清，PAUSED/serial 过期同样清）
            if (phase != GoalPhase.RUNNING || dispatchSerial != evalSerialLatch) {
                // PAUSED/INACTIVE（spec §3.3）或评估期间插话：失败判定同样过期，丢弃但清标志
                if (wasInFlight) version = changed();
            } else {
                evalFailures++;
                if (evalFailures >= config.evalFailLimit()) pauseLocked(PauseReason.EVALUATOR);
                version = changed();
            }
        }
        publish(version);
    }

    /**
     * 评估器输出协议失败入口（无 VERDICT 行/非法取值）。门同 {@link #onVerdict}（epoch + phase + serial）；
     * 放行后 {@code protocolFailures+1} 且<b>按 UNSATISFIED+stalled 同账</b>记一轮停滞（但不派发
     * 新轮：不置 pending/deadline）；stalled 达限优先 PAUSED(STALLED)（spec §7 STALLED &gt;
     * PROTOCOL），否则达 {@code protocolFailLimit} → PAUSED(PROTOCOL)，原始输出摘要记入 lastSummary。
     */
    public void onProtocolFailure(long epoch, String rawOutput) {
        long version = 0;
        synchronized (this) {
            if (epoch != this.epoch || phase.isTerminal()) return;   // 旧代迟到/终态：完全 no-op
            boolean wasInFlight = evalInFlight;
            evalInFlight = false;             // 回调即终点（同代即清，PAUSED/serial 过期同样清）
            if (phase != GoalPhase.RUNNING || dispatchSerial != evalSerialLatch) {
                // PAUSED/INACTIVE（spec §3.3）或评估期间插话：失败判定同样过期，丢弃但清标志
                if (wasInFlight) version = changed();
            } else {
                protocolFailures++;
                stalledStreak++;              // 按 UNSATISFIED+stalled 记账（不额外烧轮）
                if (stalledStreak >= config.stalledLimit()) {
                    pauseLocked(PauseReason.STALLED);
                } else if (protocolFailures >= config.protocolFailLimit()) {
                    lastSummary = abbreviateRaw(rawOutput);
                    pauseLocked(PauseReason.PROTOCOL);
                }
                version = changed();
            }
        }
        publish(version);
    }

    /**
     * 一轮对话以错误收场。仅 RUNNING 计账（INACTIVE/终态/PAUSED 的迟到事件 no-op，不改判既有
     * 暂停原因）；根因（cause 链走到底）为 {@link EmptyStreamException}（瞬态空流，交评估器判
     * stalled）或 {@link CancellationException}（Esc 取消）→ 豁免不计；其余 {@code errorStreak+1}，
     * 达 {@code errorRetry+1} 连续 → PAUSED(ERROR)。
     */
    public void onTurnError(Throwable rootCause) {
        long version = 0;
        synchronized (this) {
            if (phase != GoalPhase.RUNNING) return;
            Throwable root = unwrapRoot(rootCause);
            if (root instanceof EmptyStreamException || root instanceof CancellationException) return;
            if (++errorStreak > config.errorRetry()) pauseLocked(PauseReason.ERROR);
            version = changed();
        }
        publish(version);
    }

    /** 一轮对话正常收场：errorStreak 清零（成功重置错误连击）。INACTIVE/终态 no-op；无错误零变更。 */
    public void onTurnCompleted() {
        long version = 0;
        synchronized (this) {
            if (phase == GoalPhase.INACTIVE || phase.isTerminal()) return;
            if (errorStreak != 0) {
                errorStreak = 0;
                version = changed();
            }
        }
        publish(version);
    }

    /** 根因解包：沿 cause 链走到底（自引用/超长链防御，{@code null} 原样返回）。 */
    private static Throwable unwrapRoot(Throwable t) {
        Throwable root = t;
        for (int i = 0; i < 32 && root != null; i++) {
            Throwable cause = root.getCause();
            if (cause == null || cause == root) break;
            root = cause;
        }
        return root;
    }

    /** 协议失败摘要：压平空白 + 码点安全截 200 码点（照 {@code GoalVerdict} 缩略口径）。 */
    private static String abbreviateRaw(String raw) {
        if (raw == null) return "";
        String flat = raw.strip().replaceAll("\\s+", " ");
        if (flat.codePointCount(0, flat.length()) <= 200) return flat;
        return flat.substring(0, flat.offsetByCodePoints(0, 200)) + "…";
    }

    // ── 自动轮派发（UI 线程空闲批） ────────────────────────────────────

    /** 是否有挂起的自动轮（状态栏提示用）。 */
    public boolean hasAutoTurnPending() {
        synchronized (this) {
            return autoTurnPending;
        }
    }

    /**
     * 取走挂起的自动轮 prompt（UI 线程空闲批调用）：轮次 +1、<b>推进 dispatchSerial</b>
     * （自动轮也是对话边界）、预算与轮数复检、清 pending 与倒计时。无可发轮返回 null；
     * 预算超限 → {@link GoalPhase#BUDGET_EXCEEDED}、轮数耗尽 → {@link GoalPhase#MAX_TURNS}
     * （进终态并返回 null）。决策点顺序：phase → budget → maxTurns（软超限口径：在飞轮
     * 放行到轮末，判定只在决策点）。maxTurns=0=无上限（默认）：轮数清算恒跳过。
     */
    public String takeAutoTurn() {
        String prompt;
        long version;
        synchronized (this) {
            if (phase != GoalPhase.RUNNING || !autoTurnPending) return null;
            if (budgetExceededLocked()) {
                terminateLocked(GoalPhase.BUDGET_EXCEEDED);
                version = changed();
                prompt = null;
            } else if (config.maxTurns() > 0 && turnsUsed + 1 > config.maxTurns()) {
                terminateLocked(GoalPhase.MAX_TURNS);
                version = changed();
                prompt = null;
            } else {
                turnsUsed++;
                dispatchSerial++;             // 对话边界推进：先前锁存的评估 serial 至此过期
                autoTurnPending = false;
                gapDeadlineEpochMs = null;
                prompt = buildAutoTurnPromptLocked();
                version = changed();
            }
        }
        publish(version);
        return prompt;
    }

    /** 倒计时截止时刻（epoch ms）；无倒计时为 {@code null}。 */
    public Long gapDeadlineEpochMs() {
        synchronized (this) {
            return gapDeadlineEpochMs;
        }
    }

    /** 锁内预算判定：预算 0=关闭、未注入 accumulator 时永不清算；对 activate/恢复基线的增量 + 结转计账（{@link #spentLocked}）。 */
    private boolean budgetExceededLocked() {
        if (config.tokenBudget() == 0 || usage == null) return false;
        return spentLocked() >= config.tokenBudget();
    }

    /**
     * 锁内预算口径的已花 token = {@code carriedSpent + Δ}（Δ 为相对 activate/恢复基线的增量：Δprompt + Δcompletion；
     * carriedSpent 是跨会话恢复结转的部分，见字段注释）。未注入 accumulator 或未设 goal（无基线可言）时为 0。
     * {@link #snapshot()}（面板显示）、{@link #budgetExceededLocked}（清算判定）与 {@link #captureLocked}
     * （落盘）三处同一算式——只此一份，免得显示、判定、持久化三个口径漂移。须持有监视器。
     *
     * <p><b>只钳 Δ、不钳和</b>：accumulator 在换会话时会被整体归零，基线若取在归零之前 Δ 为负——
     * {@code max(0, carried + Δ)} 会把结转一起吃掉（900 + (−200) → 0，预算凭空回血）；
     * {@code carried + max(0, Δ)} 让结转原样保留。两者在 Δ ≥ 0 时等价（carried 恒 ≥ 0）。
     */
    private long spentLocked() {
        if (usage == null || condition == null) return 0;
        var snap = usage.snapshot();
        long delta = (snap.promptTokens() - basePromptTokens) + (snap.completionTokens() - baseCompletionTokens);
        return carriedSpent + Math.max(0, delta);
    }

    /**
     * 预算是否软超限（已花 = 结转 + 相对基线的增量 ≥ budget）。预算 0=关闭、未注入 accumulator →
     * 恒 {@code false}；只读，不触发任何状态转移——终结只在 {@link #takeAutoTurn} 决策点发生。
     */
    public boolean budgetExceeded() {
        synchronized (this) {
            return budgetExceededLocked();
        }
    }

    /**
     * 锁内合成自动轮 prompt（spec §4.1 完整文案）：语言跟随条件（{@link #CJK} 命中 → 中文模板，
     * 否则英文对照模板）；评估器结论行首轮写「（首轮）」/ "(first turn)"，累积进度空写
     * 「（尚无）」/ "(none yet)"。须持有监视器（读 condition/turnsUsed/lastEvalReason/stateLedger）。
     */
    private String buildAutoTurnPromptLocked() {
        boolean zh = CJK.matcher(condition).find();
        String reasonLine = (zh ? "评估器结论（上一轮）：" : "Evaluator verdict (previous turn): ")
                + (lastEvalReason == null ? (zh ? "（首轮）" : "(first turn)") : lastEvalReason);
        String ledgerLine = (zh ? "累积进度：" : "Cumulative progress: ")
                + (stateLedger == null || stateLedger.isBlank()
                        ? (zh ? "（尚无）" : "(none yet)") : stateLedger);
        if (zh) {
            return GoalText.continuePrefix(turnsUsed, config.maxTurns())
                    + "\n目标：" + condition + "\n" + reasonLine + "\n" + ledgerLine + "\n\n"
                    + "请继续推进。本轮结束时必须给出可复验的审计证据：执行过的命令与退出码、变更的文件列表；\n"
                    + "若认为目标已达成，请附上验证命令的原始输出。不要重复已完成的工作。";
        }
        return GoalText.continuePrefix(turnsUsed, config.maxTurns())
                + "\nGoal: " + condition + "\n" + reasonLine + "\n" + ledgerLine + "\n\n"
                + "Please continue. At the end of this turn you must provide reproducible audit evidence: the commands you ran and their exit codes, and the list of files you changed;\n"
                + "if you believe the goal is achieved, attach the raw output of the verification command. Do not repeat completed work.";
    }

    // ── 滚动记录与评估素材（Task 5） ────────────────────────────────────

    /**
     * 记录一轮素材（评估启动前由 View 空闲批调用；CodingAgent 收集接线在 Task 9）：锁内按
     * 「当前轮次 + 上一轮评估结论 + {@link GoalText#tail} 2000 字符码点安全尾部 + 工具调用数 +
     * 用户插话原文」落 {@link GoalTurnRecord}，超 {@link #MAX_HISTORY} 条 {@code pollFirst}
     * 挤掉最旧。属内部评估素材（{@link GoalStateSnapshot} 不含它）——不改可见状态，不推 UI 版本。
     * 工具调用数同时是 stalled 熔断的<b>机器信号</b>（spec §7「本轮零工具调用」，见
     * {@link #zeroToolCallsLastTurnLocked}）——最近一条记录即「本轮」。
     */
    public void recordTurnMaterial(GoalTurnMaterial material) {
        Objects.requireNonNull(material, "material");
        synchronized (this) {
            history.addLast(new GoalTurnRecord(turnsUsed, lastEvalReason,
                    GoalText.tail(material.assistantTail(), ASSISTANT_TAIL_CHARS),
                    material.toolCallCount(), material.userInterjection()));
            while (history.size() > MAX_HISTORY) history.pollFirst();
        }
    }

    /**
     * 锁内机器信号（spec §7）：最近一条滚动记录（= 被评估那轮的素材）工具调用数为 0。
     * 无素材（从未 {@link #recordTurnMaterial}，如单测直调链）= 无信号 → {@code false}，
     * 不把「没记录」误判成「零工具」。
     */
    private boolean zeroToolCallsLastTurnLocked() {
        GoalTurnRecord last = history.peekLast();
        return last != null && last.toolCallCount() == 0;
    }

    /**
     * 评估器输入快照：锁内一次性取齐条件/轮次/上限/停滞连击/账本/最近轮记录
     * （{@link EvaluationInput} 持防御性不可变副本；Task 6 的 {@code GoalEvaluator} 消费）。
     */
    public EvaluationInput buildEvaluationInput() {
        synchronized (this) {
            return new EvaluationInput(condition, turnsUsed, config.maxTurns(),
                    stalledStreak, stateLedger, List.copyOf(history));
        }
    }

    // ── 只读视图 ───────────────────────────────────────────────────────

    /** 当前 goal 代（= goalId，activate 时递增）。 */
    public long currentEpoch() {
        synchronized (this) {
            return epoch;
        }
    }

    /** 当前相位。 */
    public GoalPhase phase() {
        synchronized (this) {
            return phase;
        }
    }

    /** 面板/状态栏共用的一次性锁内快照（避免两次锁读撕裂）。 */
    public GoalStateSnapshot snapshot() {
        synchronized (this) {
            // recentTraces：onVerdict 放行时入账的评估轨迹 ≤8 条（面板「最近轨迹」的投影源）
            return new GoalStateSnapshot(phase, pauseReason, condition, turnsUsed, config.maxTurns(),
                    spentLocked(), config.tokenBudget(), stalledStreak, activatedAt,
                    List.copyOf(evalTraces), lastSummary);
        }
    }

    // ── 落库接线（Task 9） ─────────────────────────────────────────────

    /**
     * 接会话存储（Task 9 由 CodingAgent 两段式调用）。读走 {@code sessionService.getEvents}、写回
     * {@code sessionRepository.replaceEvents} 的 <b>CAS 变体</b>（中段插入没有 append 语义可用，
     * R2 后写回须带版本守卫）；版本号经 {@code sessionRepository.getEventVersion} 读取门面现取。
     * sessionId 由 supplier 现取。三者任一未接线（null）时评估结论不落库；只在装配期调用一次，
     * volatile 字段直写即可。
     */
    public void bindSession(SessionService sessionService, io.github.javaside.springai.codetui.agent.session.HistoryRewritingRepository sessionRepository,
                            Supplier<String> sessionIdSupplier) {
        this.sessionService = sessionService;
        this.sessionRepository = sessionRepository;
        this.sessionIdSupplier = sessionIdSupplier;
    }

    // ── 快照持久化（spec §4.3 / §5.3：挂 Session metadata，每次真实变化锁外同步写） ──────

    /**
     * 锁内取持久化快照。<b>须持有本类监视器</b>（读全部 goal 状态字段）；{@code List.copyOf} 给出
     * 不可变副本，调用方拿到锁外用也不会被后续变化撕扯。反向写入见 {@link #applyLocked}，这里只管出。
     */
    GoalPersistentState captureLocked() {
        return new GoalPersistentState(GoalPersistentState.VERSION, condition, phase, pauseReason, turnsUsed,
                stalledStreak, errorStreak, evalFailures, protocolFailures, stateLedger, lastEvalReason, lastSummary,
                activatedAt, spentLocked(), List.copyOf(evalTraces), List.copyOf(history));
    }

    /**
     * 落盘（包内，测试直调；生产由 {@link #publish} 在每次真实变化后自动调）。未 bind 仓库或
     * sessionId supplier 时静默跳过（桩路径）；{@link #sessionService} 与落盘无关，可为 null。
     *
     * <p><b>纪律</b>（与评估结论落库同）：IO 绝不进本类监视器——锁内只取快照，{@code findById → 改
     * metadata → save} 全在锁外；仓库异常只 {@code log.warn} 不抛，状态机已推进的事实不受影响。
     *
     * <p><b>INACTIVE 一律不写不删键</b>（spec §5.3）：{@code switchContext} 是 {@code reset()} → 换
     * id → {@code restoreFrom()} 三步<b>非原子</b>。一个已过 epoch 门、正要落盘的迟到回调若在这窗口里
     * 进锁取快照，拿到的是 <b>INACTIVE + 新 id</b>——此时写盘或删键都会抹掉目标会话的快照，随后
     * {@code restoreFrom} 读到无键、目标会话的 goal 直接丢失。INACTIVE 不写，窗口无论怎么交错都伤不到
     * 目标会话。
     *
     * <p><b>Session 不存在 → debug 跳过、不 warn</b>：Session 记录由 {@code SessionMemoryAdvisor} 在
     * <b>首个回合开始时</b>才创建，全新会话上 {@code /goal} 的 activate / takeAutoTurn 两次落盘都找
     * 不到 Session，直到第一轮结束才第一次真写盘——这是常态路径。进程在首个自动轮结束前被杀则该
     * goal 无快照，是已接受的风险（spec §5.3），不去「修」。
     *
     * <p><b>锁序 persistLock → this</b>：{@link #persistLock} 把「取快照 → 写盘」整体串行，且快照在
     * <b>落盘时刻</b>锁内现取（不是变更时取）：评估线程与 UI 线程交错时，后拿到 persistLock 的一定
     * 取到当下最新状态写盘，先取的旧快照不可能后写覆盖新快照（{@code staleWriteCannotOverwriteNewerSnapshot}）。
     */
    void persistIfBound() {
        var repo = sessionRepository; var sidSup = sessionIdSupplier;
        if (repo == null || sidSup == null) return;
        synchronized (persistLock) {
            GoalPersistentState snap; String sid;
            synchronized (this) {                          // 落盘时刻现取（不是变更时取）
                if (phase == GoalPhase.INACTIVE) return;   // INACTIVE 一律不写不删（spec §5.3 窗口）
                sid = sidSup.get(); snap = captureLocked();
            }
            if (sid == null) return;
            try {
                Session cur = repo.findById(sid);
                if (cur == null) { log.debug("goal 快照跳过：session {} 尚未创建", sid); return; }
                Map<String, Object> meta = new HashMap<>(cur.metadata() == null ? Map.of() : cur.metadata());
                meta.put(GoalPersistentState.METADATA_KEY, snap.toJson());
                repo.save(Session.builder().id(sid).createdAt(cur.createdAt()).expiresAt(cur.expiresAt())
                        .metadata(Map.copyOf(meta)).build());
            } catch (RuntimeException e) {
                log.warn("goal 快照落盘失败（session={}）：{}", sid, e.toString());
            }
        }
    }

    // ── 跨会话恢复（spec §3.5 / §5.4：读 Session metadata 的快照，非终态一律落 PAUSED(RESTORED)） ──────

    /**
     * 从会话 {@code metadata["codetui.goal"]} 的快照恢复 goal（{@code -c} 启动、{@code /resume}、{@code /fork}
     * 之后调用；调用方保证先 {@link #reset()}，且 sessionId 已换成目标会话——随后的落盘才落在它身上）。
     * 返回是否恢复出了 goal；分诊：
     * <ul>
     *   <li>未绑仓库 / sessionId 为 null / 无键 → {@code false}，零变更、零写入；</li>
     *   <li>坏 JSON、缺相位、空白 condition → {@code warn} + {@code false}：快照是我们自己写的，写出这种
     *       东西说明文件被外力动过，值得留一行；history / evalTraces 含 <b>null 元素</b>同归此类——它们若进了
     *       {@link #applyLocked} 会在 {@code ArrayDeque.addLast(null)} 上锁内 NPE 逃出去，且此前前半字段已被
     *       覆盖，所以这一条必须在锁外分诊阶段拦下；</li>
     *   <li>{@code v != VERSION} → {@code debug} + {@code false}：降级打开新版本文件是可预期的，不刷 WARN；</li>
     *   <li>快照相位 INACTIVE → {@code debug} + {@code false}：落盘从不写 INACTIVE（§5.3），真读到也只是
     *       「无 goal」，不替它造一个 PAUSED；</li>
     *   <li>其余 → 锁内 {@link #applyLocked}，锁外 publish（RESTORED 随之写回文件，幂等）→ {@code true}。</li>
     * </ul>
     *
     * <p><b>非终态一律落 {@link PauseReason#RESTORED} 而非原相位</b>（spec §4.4）：文件里的 RUNNING 是上个进程
     * 的「正在跑」，本进程里没有那条在飞的自动轮、会话历史刚重整、模型上下文刚重建——照搬 RUNNING 就是
     * 一打开程序自动续跑烧 token。原暂停原因（COMMAND/熔断）也不保留：它们描述的是上个进程里的事件，
     * 这里用户看到的只有一个事实——「这是恢复出来的」，且只认 {@code /goal-resume}（{@link #onUserDispatch}
     * 对 RESTORED 早返回）。终态原样：终态不再转移、也无续跑风险，{@code /goal} 还能查报告。
     *
     * <p>纪律同落盘：读文件/解析在锁外，锁内只写字段并推进版本；仓库异常只 {@code warn} 不抛——本方法
     * 跑在 {@code -c} 启动路径上，读不到快照不该让程序起不来。
     */
    public boolean restoreFrom(String sessionId) {
        var repo = sessionRepository;
        if (repo == null || sessionId == null) return false;
        Session cur;
        try {
            cur = repo.findById(sessionId);
        } catch (RuntimeException e) {
            log.warn("goal 快照读取失败（session={}）：{}", sessionId, e.toString());
            return false;
        }
        Object raw = (cur == null || cur.metadata() == null) ? null : cur.metadata().get(GoalPersistentState.METADATA_KEY);
        if (raw == null) return false;
        GoalPersistentState s = GoalPersistentState.fromJson(raw.toString());
        if (s == null || s.phase() == null) {
            log.warn("goal 快照损坏（session={}），按无 goal 处理", sessionId);
            return false;
        }
        if (s.v() != GoalPersistentState.VERSION) {
            log.debug("goal 快照版本不兼容（session={}，v={}，当前 v={}），按无 goal 处理",
                    sessionId, s.v(), GoalPersistentState.VERSION);
            return false;
        }
        if (s.phase() == GoalPhase.INACTIVE) {
            log.debug("goal 快照为 INACTIVE（session={}），无 goal 可恢复", sessionId);
            return false;
        }
        if (s.condition() == null || s.condition().isBlank()) {
            log.warn("goal 快照条件为空（session={}），按无 goal 处理", sessionId);
            return false;
        }
        if (s.condition().length() > MAX_CONDITION_LENGTH) {
            // activate 对超长条件是抛 IAE 拒收（见 activate）；文件后门不能反过来放行——超长 condition 每轮都进
            // 自动轮 prompt 与评估器输入。锁外分诊、整份作废，与 null 元素同一口径。
            log.warn("goal 快照条件超长（session={}，{} 字符 > 上限 {}），按坏快照处理",
                    sessionId, s.condition().length(), MAX_CONDITION_LENGTH);
            return false;
        }
        if (hasNullElement(s.history()) || hasNullElement(s.evalTraces())) {
            // 必须在 applyLocked 之前拦：ArrayDeque.addLast(null) 会 NPE，留到锁内才炸的话 condition/轮次/
            // 计数已被覆盖了一半，异常还会从 -c 启动路径逃出去。坏快照一律整份作废（锁外、零变更）。
            log.warn("goal 快照损坏（session={}）：history/evalTraces 含 null 元素，按无 goal 处理", sessionId);
            return false;
        }
        GoalPhase restored;
        long version;
        synchronized (this) {
            applyLocked(s);
            restored = phase;         // 锁内捕获：锁外读字段会与并发 activate/reset 竞态
            version = changed();
        }
        publish(version);
        log.info("goal 已从会话 {} 恢复为 {}（condition={}，turns={}）", sessionId, restored, s.condition(), s.turnsUsed());
        return true;
    }

    /**
     * 锁内把快照写回状态机（{@link #captureLocked} 的反向）。<b>须持有本类监视器。</b>
     * 逐字段覆盖 condition / 轮次 / 四族计数 / 账本 / 上一轮结论 / 终局摘要 / 激活时刻 / 轨迹 / 滚动记录，
     * 然后置控制位：相位按 {@link #restoreFrom} 的口径（非终态 → PAUSED(RESTORED)，终态原样、pauseReason
     * 清空）；pending / deadline / evalInFlight 一律清——它们是上个进程的运行时状态（待发轮、倒计时、在飞
     * 评估），本进程里没有对应的执行者，照搬就是一个永远没人消费的 pending；<b>epoch 换代</b>：本实例上
     * 可能还有旧代的在途评估回调，不换代它们会按「同代」改判刚恢复出来的状态。
     *
     * <p>token 结转：{@code carriedSpent} 取快照的 tokenSpent（钳 ≥0，文件被改负数不认），基线取<b>此刻</b>
     * accumulator 的读数——之后 {@link #spentLocked} 的 Δ 就是「恢复之后新烧的」。两个 {@code ""} 字段
     * 把 null 兜成空串：状态机的不变量是账本/摘要非 null（{@code onVerdict} 只在非 null 时覆盖账本），
     * 文件里缺字段不能把不变量打破。
     *
     * <p><b>前置条件</b>：{@code s.history()} / {@code s.evalTraces()} 不含 null <b>元素</b>（列表本身为 null 可以，
     * 下面兜成空）——{@code ArrayDeque.addLast(null)} 会 NPE，而那时 condition/轮次/计数已经写了一半。这道门由
     * {@link #restoreFrom} 在锁外分诊阶段用 {@link #hasNullElement} 把守；锁内只写字段，不重复校验。
     *
     * <p><b>字段级 sanity</b>（终审 Minor #3）：文件是手改得着的，锁内对「越界但可钳制」的值就地钳——
     * {@code turnsUsed} 钳 ≥0（负轮次让面板 N/M 与 MAX_TURNS 决策点失真）；{@code history} / {@code evalTraces}
     * 只灌<b>最后</b> {@value #MAX_HISTORY} / {@value #MAX_TRACES} 条（FIFO 口径：最新在尾、丢最旧，与运行期
     * {@code pollFirst} 同语义）——运行期两个 deque 从不超限，恢复若原样灌入，超长滚动记录会让每轮自动轮 prompt /
     * 评估器输入无界增长。超长 condition 不在此列：那是整份拒收（锁外分诊，{@link #restoreFrom}）。
     */
    void applyLocked(GoalPersistentState s) {
        condition = s.condition();
        turnsUsed = Math.max(0, s.turnsUsed());
        stalledStreak = s.stalledStreak();
        errorStreak = s.errorStreak();
        evalFailures = s.evalFailures();
        protocolFailures = s.protocolFailures();
        stateLedger = Objects.requireNonNullElse(s.stateLedger(), "");
        lastEvalReason = s.lastEvalReason();
        lastSummary = Objects.requireNonNullElse(s.lastSummary(), "");
        activatedAt = s.activatedAt();
        history.clear();
        for (GoalTurnRecord r : tailOf(s.history(), MAX_HISTORY)) history.addLast(r);
        evalTraces.clear();
        for (GoalStateSnapshot.GoalEvalTrace t : tailOf(s.evalTraces(), MAX_TRACES)) {
            evalTraces.addLast(t);
        }
        if (s.phase().isTerminal()) {
            phase = s.phase();
            pauseReason = null;
        } else {
            phase = GoalPhase.PAUSED;
            pauseReason = PauseReason.RESTORED;
        }
        autoTurnPending = false;
        gapDeadlineEpochMs = null;
        evalInFlight = false;
        epoch = goalIds.incrementAndGet();
        carriedSpent = Math.max(0, s.tokenSpent());
        var snap = usage == null ? null : usage.snapshot();
        basePromptTokens = snap == null ? 0 : snap.promptTokens();
        baseCompletionTokens = snap == null ? 0 : snap.completionTokens();
    }

    /**
     * 列表是否含 null <b>元素</b>（列表本身为 null 不算：Jackson 缺字段 → null，{@link #applyLocked} 会兜成空）。
     * 不用 {@code list.contains(null)}：{@code List.of()} 一族的不可变列表对 null 查询直接抛 NPE
     * （JDK 17 实测 {@code List.of().contains(null)} → NullPointerException），逐个遍历对任何 List 实现都安全。
     */
    private static boolean hasNullElement(List<?> list) {
        if (list == null) return false;
        for (Object e : list) {
            if (e == null) return true;
        }
        return false;
    }

    /**
     * 列表的最后 {@code n} 条（{@code n} ≥ 大小时整份；{@code null} 列表当空）——{@link #applyLocked} 灌入有界 deque
     * 用的 FIFO 截断。直接 {@code subList} 视图即可：调用方只遍历一次、不持有，Jackson 反序列化出的是 ArrayList。
     */
    private static <T> List<T> tailOf(List<T> list, int n) {
        if (list == null || list.isEmpty()) return List.of();
        return list.subList(Math.max(0, list.size() - n), list.size());
    }

    /**
     * 评估结论落库（spec §3.4，Task 13；C1 改中段插入，R2 改 <b>CAS 写回</b>）：把<b>放行</b>的
     * verdict 包成 {@link GoalText#wrapEvaluation} 合成块，作为一条 UserMessage 事件<b>插到会话最后
     * 一条 AssistantMessage 之前</b>（照 {@code CodingAgent.persistInterjection} 的中段插入先例）。
     * 本方法跑在评估器线程，与 UI 线程的 fold RMW（{@code CodingAgent.submit} 的
     * {@code foldTrailingUserIntoOutbound} 等「getEvents → 改 → replaceEvents」读-改-写）天然交错，
     * 盲写无版本守卫的 {@code replaceEvents(sid, events)} 会把窗口内他人写入的用户事件整个覆盖掉
     * （会话+磁盘同丢）。故写回走 {@code HistoryRewritingRepository.replaceEvents(String, List, long)} CAS
     * 变体，重试环 ≤{@link #CAS_RETRIES} 次：<b>先</b>读版本（{@code getEventVersion}）<b>再</b>读
     * 事件（顺序不可反——CAS 命中 ⇔ 版本读之后无人写入 ⇔ 所读事件恰为该版本的状态；先读事件则可能
     * 拿旧表配新版本号照样盲写成功）；插入标记后 CAS 写回，版本不符（竞态）→ 重读重试；重试耗尽 →
     * 放弃落库 {@code log.warn}（标记丢失属良性，<b>绝不覆盖他人写入</b>）。纪律：
     * <ul>
     *   <li><b>绝不追加尾部</b>（C1）：{@code CodingAgent.submit} 每回合无条件
     *       {@code foldTrailingUserIntoOutbound}——尾部 UserMessage 会被折进出站文本并从会话删除。
     *       追加尾部 = 轨迹被销毁 + 用户下一条消息被混成「[goal 评估]…\n\n&lt;用户文本&gt;」。插在
     *       最后一条 assistant 之前保证标记恒非尾事件（后面必跟 assistant），fold 永远够不到它；</li>
     *   <li><b>无 AssistantMessage 则跳过</b>——找不到锚点（空会话/纯 user 壳）时不落库；
     *       追加尾部只会重演 fold 事故；</li>
     *   <li><b>不进对话上下文</b>——评估器输入靠内存滚动记录（{@link #history}），落库事件只是
     *       供 {@code -c} 恢复时 HistoryReplay 渲一行「◎ goal 评估：…」的审计痕迹；</li>
     *   <li><b>失败不抛</b>——IO/仓库异常/CAS 重试耗尽 log.warn 吞掉，评估主流程（状态机已推进）
     *       不受落库影响；未接线（service/repository/sessionId 任一 null）静默跳过。</li>
     * </ul>
     * 只在 {@link #onVerdict} 放行路径的<b>锁外</b>调用（IO 不进监视器，同 publish 纪律）。
     */
    private void appendEvaluationEvent(String verdictLine, String reason) {
        SessionService ss;
        io.github.javaside.springai.codetui.agent.session.HistoryRewritingRepository repo;
        String sid;
        synchronized (this) {
            ss = this.sessionService;
            repo = this.sessionRepository;
            sid = this.sessionIdSupplier == null ? null : this.sessionIdSupplier.get();
        }
        if (ss == null || repo == null || sid == null) return;
        try {
            String markerText = GoalText.wrapEvaluation(verdictLine, reason);
            for (int attempt = 1; attempt <= CAS_RETRIES; attempt++) {
                // 先读版本后读事件（顺序不可反）：CAS 命中 ⇔ 版本读之后无人写入 ⇔ 所读事件恰为该版本状态；
                // 反序则可能拿旧事件表配新版本号盲写成功，照样覆盖他人写入。
                long expectedVersion = repo.getEventVersion(sid);
                List<SessionEvent> events = ss.getEvents(sid);
                int lastAssistant = -1;
                for (int i = events.size() - 1; i >= 0; i--) {
                    if (events.get(i).hasMessage() && events.get(i).getMessage() instanceof AssistantMessage) {
                        lastAssistant = i;
                        break;
                    }
                }
                if (lastAssistant < 0) return;   // 无锚点：跳过落库（宁缺勿尾部）
                List<SessionEvent> out = new ArrayList<>(events.size() + 1);
                out.addAll(events.subList(0, lastAssistant));
                out.add(SessionEvent.builder().sessionId(sid).message(new UserMessage(markerText)).build());
                out.addAll(events.subList(lastAssistant, events.size()));
                if (repo.replaceEvents(sid, List.copyOf(out), expectedVersion)) return;   // CAS 命中
                // 版本不符：窗口内他人（UI 线程 fold/插话补历史等 RMW）已写入 → 重读重试，绝不盲写覆盖
            }
            log.warn("goal 评估结论落库放弃（{}）：CAS 重试 {} 次均遇并发写入，本轮标记丢失（良性，不覆盖他人写入）",
                    verdictLine, CAS_RETRIES);
        } catch (RuntimeException e) {
            log.warn("goal 评估结论落库失败（{}）：{}", verdictLine, e.toString());
        }
    }
}
