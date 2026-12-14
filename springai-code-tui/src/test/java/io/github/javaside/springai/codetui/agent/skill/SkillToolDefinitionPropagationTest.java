package io.github.javaside.springai.codetui.agent.skill;

import io.github.javaside.springai.codetui.agent.seam.StubListener;
import io.github.javaside.springai.codetui.agent.tools.ToolEventCallback;
import io.github.javaside.springai.codetui.agent.tools.TurnToolLimitWiring;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 端到端：{@code ReloadableSkillTool} 经 {@code defaultTools} 烘焙进 {@link ChatClient} 后，运行期禁用一个技能，
 * <b>同一个 ChatClient、不重建</b>的<b>下一次请求</b>交给模型的 {@code Skill} 工具描述里，该技能必须已经不在。
 *
 * <p>装配与生产（{@code AgentTools.build}）同构：ToolCallingAdvisor + {@link TurnToolLimitWiring} 的 manager、
 * 注册的是被 {@link ToolEventCallback} 装饰后的同一实例。桩 ChatModel 像 OpenAiChatModel 一样，每次调用都用
 * {@link DefaultToolCallingManager} 从 options 现解工具定义——模型「收到」的就是这一步的产物。两次请求都走
 * {@code stream()}，与 {@code CodingAgent.submit} 一致。
 *
 * <p>这条用例回答的是一个具体质疑：禁用后模型为什么还能「看到」它？若这里绿，说明 code-tui 的请求路径
 * 没有缓存工具描述，问题在会话/宿主层的快照；若这里红，才是请求路径真的把旧描述发给了模型。
 */
class SkillToolDefinitionPropagationTest {

    private static final Pattern NAME = Pattern.compile("<name>(.*?)</name>");

    /** 模拟真实 ChatModel：每个请求记录当时解析出的 Skill 工具描述里有哪些技能名。 */
    private static final class CapturingModel implements ChatModel {
        final List<List<String>> skillNamesPerRequest = new ArrayList<>();

        @Override
        public ChatResponse call(Prompt prompt) {
            skillNamesPerRequest.add(skillNamesIn(prompt.getOptions()));
            return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            skillNamesPerRequest.add(skillNamesIn(prompt.getOptions()));
            return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("ok")))));
        }

        @Override
        public ChatOptions getOptions() {
            return ToolCallingChatOptions.builder().build();
        }
    }

    /** 与 OpenAiChatModel 同款：从 options 取 ToolCallback，交 ToolCallingManager 现解定义，再读 Skill 描述。 */
    private static List<String> skillNamesIn(ChatOptions options) {
        assertTrue(options instanceof ToolCallingChatOptions,
                "合并后的 options 应是 ToolCallingChatOptions，实为 " + options.getClass().getName());
        List<ToolDefinition> defs = DefaultToolCallingManager.builder().build()
                .resolveToolDefinitions((ToolCallingChatOptions) options);
        for (ToolDefinition d : defs) {
            if ("Skill".equals(d.name())) {
                Matcher m = NAME.matcher(d.description());
                List<String> names = new ArrayList<>();
                while (m.find()) {
                    names.add(m.group(1));
                }
                return names;
            }
        }
        return List.of();
    }

    @Test
    void disabledSkill_isAbsentFromNextRequestOnSameChatClient(@TempDir Path root, @TempDir Path home) throws IOException {
        writeSkill(root, "alpha", "甲技能。");
        writeSkill(root, "beta", "乙技能。");
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, home);
        // 与生产一致：注册进 ChatClient 的是被装饰后的同一实例（ToolEventCallback.getToolDefinition 透传）
        ToolCallback registered = new ToolEventCallback(tool, new StubListener());
        CapturingModel model = new CapturingModel();
        ChatClient client = ChatClient.builder(model, ObservationRegistry.NOOP, null, null,
                        ToolCallingAdvisor.builder().toolCallingManager(TurnToolLimitWiring.create()))
                .defaultTools(registered)
                .build();                                   // 装配期烘焙一次，之后绝不重建

        // 生产 CodingAgent.submit 走的是 stream()：两次请求都用 stream，与真实路径一致
        client.prompt().user("第一次").stream().content().blockLast();
        assertTrue(tool.setDisabled("alpha", true).applied(), "前置：禁用已应用");
        client.prompt().user("第二次").stream().content().blockLast();   // 同一个 ChatClient、同一次装配

        assertEquals(Set.of("alpha", "beta"), new HashSet<>(model.skillNamesPerRequest.get(0)), "切换前：两个都在");
        assertEquals(Set.of("beta"), new HashSet<>(model.skillNamesPerRequest.get(1)),
                "切换后的下一个请求，交给模型的 Skill 描述里不该再有 alpha——禁用必须对模型即时不可见");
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
