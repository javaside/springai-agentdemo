package io.github.javaside.springai.agent;

import io.github.javaside.springai.agent.demo.ChatMemoryDemo;
import io.github.javaside.springai.agent.demo.Demo;
import io.github.javaside.springai.agent.demo.MultiStepAgentDemo;
import io.github.javaside.springai.agent.demo.SessionBasicsDemo;
import io.github.javaside.springai.agent.demo.SessionCompactionDemo;
import io.github.javaside.springai.agent.demo.SessionCustomEventDemo;
import io.github.javaside.springai.agent.demo.SessionEventFilterDemo;
import io.github.javaside.springai.agent.demo.SessionMemoryDemo;
import io.github.javaside.springai.agent.demo.SessionRecallDemo;
import io.github.javaside.springai.agent.demo.SkillToolDemo;
import io.github.javaside.springai.agent.demo.TodoWriteToolDemo;
import io.github.javaside.springai.agent.demo.ToolCallingDemo;
import io.github.javaside.springai.agent.demo.ToolMemoryAdvisorDemo;
import io.github.javaside.springai.agent.demo.ToolSearchDemo;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.deepseek.DeepSeekChatModel;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.deepseek.api.DeepSeekApi;

import java.util.List;

/**
 * springai-agent-demo 入口 —— 纯 Java，不依赖 Spring Boot。
 *
 * <p>和 core 一样，DeepSeekApi / ChatModel / ChatClient 都由我们手动创建。
 * （MCP 示例因为配置较重、最能体现 Spring Boot 的便利，已迁到 springai-boot-demo。）
 */
public class AgentDemoApplication {

    public static void main(String[] args) {
        String apiKey = System.getenv("DEEPSEEK_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            System.out.println("⚠️  未检测到环境变量 DEEPSEEK_API_KEY，调用 DeepSeek 的示例会失败。");
            System.out.println("   设置方式（macOS/Linux）：export DEEPSEEK_API_KEY=你的key  然后重新运行。\n");
        }

        DeepSeekApi deepSeekApi = DeepSeekApi.builder()
                .apiKey(apiKey == null ? "" : apiKey)
                .baseUrl("https://api.deepseek.com")
                .build();

        // 模型名用字符串 "deepseek-chat"（枚举常量 DEEPSEEK_CHAT 在 2.0 已 @Deprecated）
        DeepSeekChatModel chatModel = DeepSeekChatModel.builder()
                .deepSeekApi(deepSeekApi)
                .options(DeepSeekChatOptions.builder()
                        .build())
                .build();

        new ConsoleMenu("Spring AI 智能体（Agent）示例（原始 API）", demos(buildChatClient(chatModel))).run();
    }

    /**
     * 所有示例共享的 ChatClient。会话 advisors 不挂在这里：会话记忆 advisor 要求每个请求都带会话 id，
     * 缺了会直接抛异常，所以由各个会话示例按请求传入（见 {@code SessionDemoSupport}）。
     */
    static ChatClient buildChatClient(ChatModel chatModel) {
        return ChatClient.builder(chatModel)
                .defaultSystem("你是一个会使用工具的中文 AI 助手。需要外部信息时请调用合适的工具，再据此回答。")
                .build();
    }

    /**
     * 全部示例，按菜单顺序排列（与各自的 {@code order()} 一致）。示例 3 / 4 / 8 是不调模型的会话课，无参构造。
     */
    static List<Demo> demos(ChatClient chatClient) {
        return List.of(
                new ToolCallingDemo(chatClient),
                new ChatMemoryDemo(chatClient),
                new SessionBasicsDemo(),
                new SessionEventFilterDemo(),
                new SessionMemoryDemo(chatClient),
                new SessionCompactionDemo(chatClient),
                new SessionRecallDemo(chatClient),
                new SessionCustomEventDemo(),
                new MultiStepAgentDemo(chatClient),
                new ToolMemoryAdvisorDemo(chatClient),
                new ToolSearchDemo(chatClient),
                new SkillToolDemo(chatClient),
                new TodoWriteToolDemo(chatClient)
        );
    }
}
