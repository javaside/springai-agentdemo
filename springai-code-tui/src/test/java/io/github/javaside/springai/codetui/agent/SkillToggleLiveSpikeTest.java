package io.github.javaside.springai.codetui.agent;

import io.github.javaside.springai.codetui.agent.llm.ProviderRegistry;
import io.github.javaside.springai.codetui.agent.llm.StreamRetryConfig;
import io.github.javaside.springai.codetui.agent.llm.StreamRetryConfig.StreamRetryMode;
import io.github.javaside.springai.codetui.agent.llm.ZhipuProvider;
import io.github.javaside.springai.codetui.agent.seam.StubListener;
import io.github.javaside.springai.codetui.agent.skill.SkillCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真机端到端：真实装配 + 真实智谱端点，<b>全新上下文里先禁用再提问</b>，让模型逐字抄 Skill 描述。
 *
 * <p><b>为什么是「抄描述」而不是「列名字」</b>：名字在对话历史里出现过，模型可能照抄历史而不是读当前工具定义——
 * 上一轮我自己报的清单就栽在这上面（历史里有旧清单，无法分辨是新读的还是照抄的）。描述原文从没进过消息历史，
 * 抄得出来就只可能来自<b>当前请求</b>的工具定义。SECRET- 标记让「抄对了」可机检。
 *
 * <p>门控同其余真机用例：没配 {@code ZHIPU_API_KEY} 自动跳过。隔离 {@code user.home}，不读本机用户级技能。
 *
 * <p><b>实测记录（2026-12-14，glm-5.4 · coding 端点）</b>：禁用后首问答「alpha: NOT PRESENT」并逐字抄出 beta；
 * 同一进程重新启用后再问，两个都逐字抄出。配合离线的 {@code SkillToggleWirePropagationTest} 可确定：
 * 「禁用后模型仍列得出该技能」不是本工程发了旧描述，而是自报清单时照抄了对话历史里的旧清单。
 */
@EnabledIfEnvironmentVariable(named = "ZHIPU_API_KEY", matches = ".+")
class SkillToggleLiveSpikeTest {

    private static final String ALPHA_DESC = "Alpha skill. SECRET-ALPHA-7f3a: the quick brown fox jumps over the lazy dog near the riverbank.";
    private static final String BETA_DESC = "Beta skill. SECRET-BETA-9c2e: pack my box with five dozen liquor jugs and bring them upstairs.";
    private static final String ASK = ("只看你当前 Skill 工具描述里的 <available_skills>。对 alpha 和 beta 两个名字分别回答："
            + "在列表里就逐字抄出它的 <description> 全文（含 SECRET- 开头的标记），不在就回答 NOT PRESENT。"
            + "格式两行：alpha: … 和 beta: …");

    @TempDir Path root;
    @TempDir Path fakeHome;

    static final class CapturingListener extends StubListener {
        final StringBuilder text = new StringBuilder();
        final List<Long> completed = new CopyOnWriteArrayList<>();
        final List<Object[]> errors = new CopyOnWriteArrayList<>();

        @Override public void onAssistantToken(long turnId, String token) { text.append(token); }
        @Override public void onTurnComplete(long turnId) { completed.add(turnId); }
        @Override public void onError(long turnId, Throwable error) { errors.add(new Object[]{turnId, error}); }
    }

    @Test
    void disabledBeforeAsking_isInvisibleToTheModel_andReenabledIsVisibleAgain() throws Exception {
        writeSkill(root, "alpha", ALPHA_DESC);
        writeSkill(root, "beta", BETA_DESC);

        String prevHome = System.getProperty("user.home");
        System.setProperty("user.home", fakeHome.toString());
        try {
            ProviderRegistry registry = new ProviderRegistry(List.of(new ZhipuProvider(
                    System.getenv("ZHIPU_API_KEY"), System.getenv("ZHIPU_BASE_URL"))));
            CapturingListener lis = new CapturingListener();
            StreamRetryConfig cfg = new StreamRetryConfig(StreamRetryMode.OFF);
            AgentTools.AgentRuntime rt = AgentTools.build(registry, root, lis, null, AgentTools.testEngine(root), cfg);
            CodingAgent agent = new CodingAgent(registry, rt.clients(), lis, "live", new AtomicLong(),
                    rt.sessionService(), rt.manualStrategy(), rt.tokenCountEstimator(), rt.skills(), rt.skillTool(),
                    rt.sessionRepository(), rt.reloadableSkill(), rt.subagentRunner(), rt.fileExternalizer(),
                    null, rt.permissionEngine(), rt.visionModels(), rt.backgroundRegistry(), rt.backgroundResults(),
                    rt.interjections(), null, rt.systemPromptTokens(), cfg);
            AgentTools.wireL1(rt, agent);

            // 第一问之前就禁用：上下文里没有任何旧清单可抄
            assertTrue(agent.setSkillEnabled("alpha", false).applied(), "前置：禁用已应用");
            String afterDisable = ask(agent, lis);
            System.out.println("[live] 禁用后模型回答：\n" + afterDisable);
            assertFalse(afterDisable.contains("SECRET-ALPHA"),
                    "禁用后模型不该看得到 alpha 的描述——看得到就说明发给模型的 Skill 描述里还有它");
            assertTrue(afterDisable.contains("SECRET-BETA"), "对照组：未禁用的 beta 应可见");

            // 同一进程内再启用：下一问必须重新看得到
            assertTrue(agent.setSkillEnabled("alpha", true).applied(), "前置：启用已应用");
            String afterEnable = ask(agent, lis);
            System.out.println("[live] 重新启用后模型回答：\n" + afterEnable);
            assertTrue(afterEnable.contains("SECRET-ALPHA") && afterEnable.contains("SECRET-BETA"),
                    "重新启用后两个都应可见");
        } finally {
            if (prevHome == null) System.clearProperty("user.home");
            else System.setProperty("user.home", prevHome);
        }
    }

    private static String ask(CodingAgent agent, CapturingListener lis) throws InterruptedException {
        lis.text.setLength(0);
        lis.completed.clear();
        agent.submit(ASK);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(180);
        while (lis.errors.isEmpty() && lis.completed.isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(!lis.errors.isEmpty() || !lis.completed.isEmpty(), "回合 180s 内没有终态");
        assertTrue(lis.errors.isEmpty(), "回合不应 onError：" + lis.errors);
        return lis.text.toString();
    }

    private static void writeSkill(Path base, String name, String description) throws IOException {
        Path dir = base.resolve(SkillCatalog.DIR_NAME).resolve(name);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("SKILL.md"), """
                ---
                name: %s
                description: %s
                ---

                正文。
                """.formatted(name, description));
    }
}
