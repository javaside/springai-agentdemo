package io.github.javaside.springai.codetui.agent;

import com.sun.net.httpserver.HttpServer;
import io.github.javaside.springai.codetui.agent.llm.ProviderRegistry;
import io.github.javaside.springai.codetui.agent.llm.StreamRetryConfig;
import io.github.javaside.springai.codetui.agent.llm.StreamRetryConfig.StreamRetryMode;
import io.github.javaside.springai.codetui.agent.llm.ZhipuProvider;
import io.github.javaside.springai.codetui.agent.seam.StubListener;
import io.github.javaside.springai.codetui.agent.skill.SkillCatalog;
import io.github.javaside.springai.codetui.agent.skill.SkillToggleResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HTTP 边界守卫：经<b>真实装配</b>（{@code AgentTools.build} → 全参 {@code CodingAgent} → 真实 {@link ZhipuProvider}
 * 的 {@code OpenAiChatModel}）把请求打到进程内假端点，逐个记下请求体，断言两回合之间热切换技能后，
 * <b>下一个线上请求的 {@code tools} 里 {@code Skill} 描述</b>已不含被禁用的技能。
 *
 * <p><b>为什么要有这一层</b>（2026-12-14 排查记录）：真机上出现「面板禁用后，模型仍把该技能列在可用清单里」。
 * 逐层取证：{@code SkillToolDefinitionPropagationTest} 绿（Spring AI options 层不缓存工具定义）→ 本用例绿
 * （本工程发到 HTTP 的请求体已是新的）→ 真机端到端（{@code SkillToggleLiveSpikeTest}）禁用 / 启用两个方向都对。
 * 最终定性为<b>量具问题</b>：让模型「列一遍技能名」时，对话历史里已有上一轮的清单，模型可能照抄历史而不是读
 * 当前工具定义。故这里把「发出去的到底是什么」钉在 HTTP 边界——它不依赖模型自报；再有人怀疑
 * 「是不是把旧描述发出去了」，跑这一条即可。与 options 层那条的区别：这里多走了 {@code CodingAgent.submit}
 * 的 advisor 链、各 ChatModel 包装层与 OpenAI SDK 序列化，即模型之前的全部本工程代码。
 *
 * <p>离线：端点是进程内假服务器，不需要 API key。
 */
class SkillToggleWirePropagationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern NAME = Pattern.compile("<name>(.*?)</name>");

    @TempDir Path root;
    @TempDir Path fakeHome;

    static final class RecordingListener extends StubListener {
        final List<Long> completed = new CopyOnWriteArrayList<>();
        final List<Object[]> errors = new CopyOnWriteArrayList<>();

        @Override public void onTurnComplete(long turnId) { completed.add(turnId); }
        @Override public void onError(long turnId, Throwable error) { errors.add(new Object[]{turnId, error}); }
    }

    @Test
    void hotToggle_isReflectedInNextWireRequest() throws Exception {
        writeSkill(root, "alpha", "甲技能。");
        writeSkill(root, "beta", "乙技能。");

        List<JsonNode> bodies = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            bodies.add(MAPPER.readTree(exchange.getRequestBody().readAllBytes()));
            byte[] response = ("data: {\"id\":\"x\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"ok\"},\"finish_reason\":null}],\"created\":1,\"model\":\"glm-5.4\",\"object\":\"chat.completion.chunk\"}\n\n"
                    + "data: {\"id\":\"x\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}],\"created\":1,\"model\":\"glm-5.4\",\"object\":\"chat.completion.chunk\",\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":1,\"total_tokens\":11}}\n\n"
                    + "data: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        String prevHome = System.getProperty("user.home");
        System.setProperty("user.home", fakeHome.toString());   // 隔离真实 ~ 下三层用户级技能目录
        try {
            ProviderRegistry registry = new ProviderRegistry(List.of(new ZhipuProvider("fake-key",
                    "http://127.0.0.1:" + server.getAddress().getPort())));
            RecordingListener lis = new RecordingListener();
            StreamRetryConfig cfg = new StreamRetryConfig(StreamRetryMode.ALL);
            AgentTools.AgentRuntime rt = AgentTools.build(registry, root, lis, null, AgentTools.testEngine(root), cfg);
            // CodeTuiApplication 形装配（mcpRegistry/usageAccumulator 测试为 null）
            CodingAgent agent = new CodingAgent(registry, rt.clients(), lis, "wire", new AtomicLong(),
                    rt.sessionService(), rt.manualStrategy(), rt.tokenCountEstimator(), rt.skills(), rt.skillTool(),
                    rt.sessionRepository(), rt.reloadableSkill(), rt.subagentRunner(), rt.fileExternalizer(),
                    null, rt.permissionEngine(), rt.visionModels(), rt.backgroundRegistry(), rt.backgroundResults(),
                    rt.interjections(), null, rt.systemPromptTokens(), cfg);
            AgentTools.wireL1(rt, agent);

            agent.submit("第一次");
            awaitTurnEnd(lis);

            SkillToggleResult toggled = agent.setSkillEnabled("alpha", false);
            assertTrue(toggled.applied(), "前置：热切换已应用");

            agent.submit("第二次");
            awaitTurnEnd(lis);

            // 只看带 Skill 工具的请求（主 agent 回合各一个；辅助请求不带工具）
            List<List<String>> perRequest = bodies.stream()
                    .filter(body -> toolNames(body).contains("Skill"))
                    .map(SkillToggleWirePropagationTest::skillNames)
                    .toList();
            assertEquals(2, perRequest.size(), "应恰有两个带 Skill 工具的请求（两回合各一），实为 " + bodies.size() + " 个请求");
            assertEquals(Set.of("alpha", "beta"), new HashSet<>(perRequest.get(0)), "切换前：两个都在");
            assertEquals(Set.of("beta"), new HashSet<>(perRequest.get(1)),
                    "热切换后的下一个线上请求，tools 里的 Skill 描述不该再含 alpha");
        } finally {
            if (prevHome == null) System.clearProperty("user.home");
            else System.setProperty("user.home", prevHome);
            server.stop(0);
        }
    }

    private static void awaitTurnEnd(RecordingListener lis) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (lis.errors.isEmpty() && lis.completed.isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(!lis.errors.isEmpty() || !lis.completed.isEmpty(), "回合 20s 内没有终态");
        assertTrue(lis.errors.isEmpty(), "回合不应 onError：" + lis.errors);
        lis.completed.clear();
    }

    private static List<String> toolNames(JsonNode body) {
        List<String> names = new ArrayList<>();
        for (JsonNode tool : body.path("tools")) {
            names.add(tool.path("function").path("name").asString(""));
        }
        return names;
    }

    /** 取请求体里 {@code Skill} 工具描述中的技能名（{@code <name>}）；该请求没有 Skill 工具则为空列表。 */
    private static List<String> skillNames(JsonNode body) {
        for (JsonNode tool : body.path("tools")) {
            JsonNode function = tool.path("function");
            if ("Skill".equals(function.path("name").asString(""))) {
                Matcher m = NAME.matcher(function.path("description").asString(""));
                List<String> names = new ArrayList<>();
                while (m.find()) {
                    names.add(m.group(1));
                }
                return names;
            }
        }
        return List.of();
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
