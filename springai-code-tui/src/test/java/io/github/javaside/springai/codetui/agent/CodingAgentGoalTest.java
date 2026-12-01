package io.github.javaside.springai.codetui.agent;

import io.github.javaside.springai.codetui.agent.goal.GoalConfig;
import io.github.javaside.springai.codetui.agent.goal.GoalManager;
import io.github.javaside.springai.codetui.agent.goal.GoalPersistentState;
import io.github.javaside.springai.codetui.agent.goal.GoalPhase;
import io.github.javaside.springai.codetui.agent.goal.GoalTurnMaterial;
import io.github.javaside.springai.codetui.agent.goal.PauseReason;
import io.github.javaside.springai.codetui.agent.interjection.InterjectionText;
import io.github.javaside.springai.codetui.agent.llm.EmptyStreamException;
import io.github.javaside.springai.codetui.agent.seam.StubListener;
import io.github.javaside.springai.codetui.agent.session.FileSessionRepository;
import io.github.javaside.springai.codetui.agent.session.TokenUsageAccumulator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.compaction.CompactionResult;
import org.springframework.ai.session.compaction.CompactionStrategy;
import org.springframework.ai.session.compaction.CompactionTrigger;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CodingAgent 的 goal 接线（Task 9）四条守卫：
 *
 * <ol>
 *   <li><b>clearContext 联动复位 goal</b>——/clear 换新会话时活动 goal 回 {@code INACTIVE}（不是 CLEARED）：
 *       那个目标是冲着旧会话定的，会话没了还让它驱动自动轮等于对着空气干活；但旧会话的落盘快照要原样保留
 *       ——它可能正 PAUSED 等着 {@code /resume} 回来恢复（spec §3.5）；{@code switchContext} 到带快照的
 *       目标会话则末尾 {@code restoreFrom} 恢复成 {@code PAUSED(RESTORED)}；</li>
 *   <li><b>handleError 通知 + 豁免口径</b>——普通错误计入（errorRetry=0 时一次即 PAUSED(ERROR)，
 *       phase 变化可断言），{@link EmptyStreamException}（瞬态空流）与 CancellationException 包装
 *       （Esc 取消）不计数；解包在 {@code GoalManager.onTurnError} 内做，agent 传原始 err；</li>
 *   <li><b>collectGoalMaterial 倒扫</b>——从会话尾部往前：跳过尾部插话取 unwrap 原文、
 *       第一条真实 UserMessage 停（本轮边界）、区间内最后一条 AssistantMessage 是本轮末文本、
 *       ToolResponseMessage 计工具调用数；</li>
 *   <li><b>边界形状</b>——尾部无插话 → interjection null；插话后无 AssistantMessage →
 *       assistantTail 取再前一条；空会话 → ("", 0, null)。</li>
 * </ol>
 *
 * <p>构造走最轻的 7 参 telescoping 重载（同 {@code CodingAgentClearContextTest}）：
 * 本四处测试不触发 ChatClient / 压缩 / token 估算，全传 null；listener 用 {@link StubListener}
 * 兜住 handleError 的 onError；goal 侧直接 new 真 {@link GoalManager}（不必 mock，断言 phase 即可）。
 */
class CodingAgentGoalTest {

    /** errorRetry=0：一条非豁免错误就把 goal 打进 PAUSED(ERROR)，错误计数差可直接读相态。 */
    private static GoalConfig config() {
        return new GoalConfig(25, 3, 0L, 0, 0, 1, 1, 5, "");
    }

    private static GoalManager activatedGoal() {
        GoalManager gm = new GoalManager(config(), null);
        gm.activate("把所有测试跑绿");
        return gm;
    }

    private static CodingAgent agentWith(SessionService sessions) {
        return new CodingAgent(null, new StubListener(), "s", new AtomicLong(), sessions, null, null);
    }

    private static SessionEvent event(Message m) {
        return SessionEvent.builder().sessionId("s").message(m).build();
    }

    /** 只回放预置事件的假 SessionService（同 {@code CodingAgentContextTest} 桩）。 */
    private static final class StubSessionService implements SessionService {
        final List<SessionEvent> events;
        StubSessionService(List<SessionEvent> events) { this.events = events; }
        @Override public List<SessionEvent> getEvents(String id, EventFilter f) { return events; }
        @Override public List<Message> getMessages(String id) { return events.stream().map(SessionEvent::getMessage).toList(); }
        @Override public Session create(CreateSessionRequest r) { throw new UnsupportedOperationException(); }
        @Override public Session findById(String id) { throw new UnsupportedOperationException(); }
        // 官方 2.1.0：findByUserId 并入 findByMetadata；appendEvents/getEventVersion 为新抽象方法，本桩用不到，给最小实现
        @Override public List<Session> findByMetadata(String name, String value) { throw new UnsupportedOperationException(); }
        @Override public void delete(String id) { throw new UnsupportedOperationException(); }
        @Override public int deleteExpiredSessions(Instant i) { throw new UnsupportedOperationException(); }
        @Override public void appendEvent(SessionEvent e) { throw new UnsupportedOperationException(); }
        @Override public boolean appendEvents(String id, List<SessionEvent> events, long expectedVersion) { throw new UnsupportedOperationException(); }
        @Override public long getEventVersion(String id) { return 0L; }
        @Override public CompactionResult compact(String id, CompactionTrigger t, CompactionStrategy s) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    void clearContextClearsGoal() {
        GoalManager gm = activatedGoal();
        CodingAgent agent = agentWith(null);
        agent.bindGoal(gm, null, null);
        assertEquals(GoalPhase.RUNNING, gm.phase(), "前置：goal 已激活");

        agent.clearContext();

        assertEquals(GoalPhase.INACTIVE, gm.phase(), "/clear 换新会话：goal 回 INACTIVE（不是 CLEARED——旧会话快照要留给 /resume）");
        assertSame(gm, agent.goal());
    }

    @Test void switchContextRestoresGoalFromTargetSession(@TempDir Path dir) {
        FileSessionRepository repo = new FileSessionRepository(dir);
        String target = "20261128T000000-target";
        repo.saveIfAbsent(Session.builder().id(target).createdAt(Instant.now()).expiresAt(null).build());
        GoalManager seed = new GoalManager(config(), null);
        seed.bindSession(null, repo, () -> target);
        seed.activate("上次没跑完的目标");                       // 落 RUNNING 快照到 target
        GoalManager gm = new GoalManager(config(), null);
        CodingAgent agent = agentWith(null);
        agent.bindGoal(gm, null, null);
        gm.bindSession(null, repo, () -> agent.sessionId());   // 7 参构造的 sessionRepository 为 null，这里补真仓库

        agent.switchContext(target);

        assertEquals(GoalPhase.PAUSED, gm.phase());
        assertEquals(PauseReason.RESTORED, gm.snapshot().pauseReason(), "reset → 换 id → restoreFrom(target) 顺序正确");
        assertEquals("上次没跑完的目标", gm.snapshot().condition());
        // 「RESTORED 写回落在目标会话」要从文件读回来的快照上断相位：seed 落盘的是 RUNNING/null，断 v()==VERSION
        // 对「switchContext 压根没调 restoreFrom」的变异没有鉴别力（seed 的快照原样留着、版本号照样相等）。
        GoalPersistentState persisted = GoalPersistentState.fromJson(
                repo.findById(target).metadata().get(GoalPersistentState.METADATA_KEY).toString());
        assertEquals(GoalPhase.PAUSED, persisted.phase(), "RESTORED 写回落在目标会话（文件里原是 RUNNING）");
        assertEquals(PauseReason.RESTORED, persisted.pauseReason(), "写回的暂停原因是 RESTORED（文件里原是 null）");
        assertEquals("上次没跑完的目标", persisted.condition());
    }

    /**
     * 顺序守卫：{@code switchContext} 里 {@code usageAccumulator.reset()} 必须先于 {@code restoreFrom}。
     * {@code restoreFrom} 把<b>此刻</b> accumulator 的读数取作预算基线（{@code spentLocked} = 结转 + 相对基线的 Δ），
     * 基线若取在归零之前，恢复后每记一笔用量 Δ 都是负的、被钳成 0——结转 900 之后新烧的 120 凭空消失、
     * 预算 1000 永远清算不到（{@code GoalPersistenceTest.carriedSpentSurvivesAccumulatorReset} 钉的是 GoalManager
     * 侧的兜底「负 Δ 不吃结转」，本条钉的是 CodingAgent 侧的顺序：基线就该取在归零之后）。
     *
     * <p>只断 {@code tokenSpent()==900} 杀不死反序变异：两种顺序下此刻都是 900（反序时 Δ 为负、钳 0）。
     * 必须再记一笔用量、断 Δ 被如实计入——反序时读数 120 &lt; 旧基线 220，Δ = −100 → 仍 900，红。
     */
    @Test void switchContextResetsUsageBeforeRestoringGoal(@TempDir Path dir) {
        FileSessionRepository repo = new FileSessionRepository(dir);
        String target = "20261128T000000-order";
        repo.saveIfAbsent(Session.builder().id(target).createdAt(Instant.now()).expiresAt(null).build());
        GoalPersistentState snap = new GoalPersistentState(GoalPersistentState.VERSION, "带着预算的目标", GoalPhase.RUNNING,
                null, 2, 0, 0, 0, 0, "", "", "", Instant.now(), 900, List.of(), List.of());
        repo.save(Session.builder().id(target).createdAt(Instant.now()).expiresAt(null)
                .metadata(java.util.Map.of(GoalPersistentState.METADATA_KEY, snap.toJson())).build());
        TokenUsageAccumulator acc = new TokenUsageAccumulator();
        acc.record(new org.springframework.ai.chat.metadata.DefaultUsage(200, 20, 220, null, 0L, 0L));   // 旧会话残留读数 220
        // 23 参全参构造（accumulator 是 final 字段、无 bind 方法，7 参桩路径硬编码 null）：照 CodingAgentSwitchContextTest。
        // skills 必须传 List.of()（null 会在构造器 List.copyOf 处 NPE）；sessionRepository 直接给真仓库：bindGoal 会把它
        // 闭包给 GoalManager，switchContext 末尾的 restoreFrom 才读得到快照。其余依赖本测试不触及，传 null。
        // 参数位以 23 参构造器签名为准：…, 9 skills, 10 skillTool, 11 sessionRepository, …, 21 usageAccumulator,
        // 22 systemPromptTokens, 23 retryConfig（执行时对齐，断言语义不变）。
        CodingAgent agent = new CodingAgent(null, null, null, "old-session", new AtomicLong(), null, null, null,
                List.of(), null, repo, null, null, null, null, null, null, null, null, null,
                acc, 0L, null);
        GoalManager gm = new GoalManager(new GoalConfig(25, 3, 1_000L, 0, 2, 2, 3, 60, ""), acc);   // 预算 1000
        agent.bindGoal(gm, null, null);

        agent.switchContext(target);

        assertEquals(GoalPhase.PAUSED, gm.phase(), "前置：目标会话快照已恢复");
        assertEquals(900, gm.snapshot().tokenSpent(), "已花 = 结转 900 + Δ0（基线取在归零之后）");
        acc.record(new org.springframework.ai.chat.metadata.DefaultUsage(100, 20, 120, null, 0L, 0L));   // 恢复后新烧 120
        assertEquals(1020, gm.snapshot().tokenSpent(), "恢复后的用量 Δ 必须如实计入：反序（先 restore 后 reset）时基线=220，Δ=−100 被钳 0 → 仍 900");
        assertTrue(gm.budgetExceeded(), "1020 ≥ 1000：预算须能清算到（反序时停在 900，永远清不到）");
    }

    @Test
    void handleErrorNotifiesGoalAndEmptyStreamExempt() {
        // (a) 普通异常：计入错误（errorRetry=0 → 一次即 PAUSED(ERROR)）
        GoalManager hit = activatedGoal();
        CodingAgent a1 = agentWith(null);
        a1.bindGoal(hit, null, null);
        a1.handleError(new RuntimeException("boom"), 1L);
        assertEquals(GoalPhase.PAUSED, hit.snapshot().phase(), "普通错误应经 onTurnError 计入熔断");
        assertEquals(io.github.javaside.springai.codetui.agent.goal.PauseReason.ERROR,
                hit.snapshot().pauseReason(), "连续错误熔断的原因是 ERROR");

        // (b) EmptyStreamException（瞬态空流）：豁免不计数 → 仍 RUNNING
        GoalManager exemptStream = activatedGoal();
        CodingAgent a2 = agentWith(null);
        a2.bindGoal(exemptStream, null, null);
        a2.handleError(new EmptyStreamException("空流"), 1L);
        assertEquals(GoalPhase.RUNNING, exemptStream.phase(), "空流豁免不得计入错误");

        // (c) CancellationException 包装（Esc 取消）：沿 cause 链豁免 → 仍 RUNNING
        GoalManager exemptCancel = activatedGoal();
        CodingAgent a3 = agentWith(null);
        a3.bindGoal(exemptCancel, null, null);
        a3.handleError(new RuntimeException("wrap", new CancellationException()), 1L);
        assertEquals(GoalPhase.RUNNING, exemptCancel.phase(), "取消包装豁免不得计入错误");
    }

    @Test
    void collectGoalMaterialScansSessionTail() {
        // 本轮形状（oldest-first）：
        // User(正常) → Assistant(toolCalls×2) → ToolResponse×2 → Assistant(最终回答) → User(插话)
        AssistantMessage toolCallTurn = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(
                        new AssistantMessage.ToolCall("c1", "function", "Bash", "{\"command\":\"mvn test\"}"),
                        new AssistantMessage.ToolCall("c2", "function", "Read", "{\"path\":\"a.java\"}")))
                .build();
        ToolResponseMessage toolResponses = ToolResponseMessage.builder()
                .responses(List.of(
                        new ToolResponse("c1", "Bash", "BUILD SUCCESS"),
                        new ToolResponse("c2", "Read", "class A {}")))
                .build();
        List<SessionEvent> events = List.of(
                event(new UserMessage("修复编译错误")),
                event(toolCallTurn),
                event(toolResponses),
                event(new AssistantMessage("最终回答文本：编译已修复。")),
                event(new UserMessage(InterjectionText.wrap("快点收尾"))));

        CodingAgent agent = agentWith(new StubSessionService(events));
        GoalTurnMaterial m = agent.collectGoalMaterial();

        assertEquals("最终回答文本：编译已修复。", m.assistantTail(), "assistantTail 取区间内最后一条 AssistantMessage 全文");
        assertEquals(2, m.toolCallCount(), "工具调用数按区间内 ToolResponse 计数");
        assertEquals("快点收尾", m.userInterjection(), "尾部插话取 unwrap 原文");
    }

    @Test
    void collectGoalMaterialSkipsTrailingInterjectionsOnly() {
        // (a) 尾部无插话：interjection 为 null
        CodingAgent noInterjection = agentWith(new StubSessionService(List.of(
                event(new UserMessage("问题一")),
                event(new AssistantMessage("回答一")))));
        GoalTurnMaterial plain = noInterjection.collectGoalMaterial();
        assertEquals("回答一", plain.assistantTail());
        assertEquals(0, plain.toolCallCount());
        assertNull(plain.userInterjection(), "尾部无插话时 interjection 为 null");

        // (b) 插话后无 AssistantMessage：assistantTail 取插话之前那条
        CodingAgent trailingOnly = agentWith(new StubSessionService(List.of(
                event(new UserMessage("问题一")),
                event(new AssistantMessage("回答一")),
                event(new UserMessage(InterjectionText.wrap("插话原文"))))));
        GoalTurnMaterial withInterjection = trailingOnly.collectGoalMaterial();
        assertEquals("回答一", withInterjection.assistantTail(), "插话后无 assistant 时取再前一条 AssistantMessage");
        assertEquals("插话原文", withInterjection.userInterjection(), "尾部插话取 unwrap 原文");
    }

    @Test
    void collectGoalMaterialEmptySessionYieldsBlankMaterial() {
        CodingAgent agent = agentWith(new StubSessionService(List.of()));
        GoalTurnMaterial m = agent.collectGoalMaterial();
        assertNotNull(m, "空会话仍返回素材对象（不返回 null，省调用方判空）");
        assertEquals("", m.assistantTail(), "空会话 assistantTail 为空串");
        assertEquals(0, m.toolCallCount());
        assertNull(m.userInterjection());
    }
}
