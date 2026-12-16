package io.github.javaside.springai.codetui.agent;

import io.github.javaside.springai.codetui.agent.llm.DeepSeekProvider;
import io.github.javaside.springai.codetui.agent.llm.ProviderRegistry;
import io.github.javaside.springai.codetui.agent.permission.ToolCategory;
import io.github.javaside.springai.codetui.agent.permission.ToolRegistry;
import io.github.javaside.springai.codetui.agent.tools.PermissionCallback;
import io.github.javaside.springai.codetui.ui.ConversationState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.tool.ToolCallback;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 官方会话召回工具（{@code SessionRecallTools}，注册名 {@value #RECALL}）的装配契约。
 *
 * <p>存储层（append-only 压缩 + boundary 落盘）早已就绪，本类钉的是「接线」四件事：
 * 主 agent 工具集里有它、子 agent 没有它（子 agent 无会话记忆，挂了恒返回 unavailable）、
 * 权限登记表把它判为 INTERNAL（不登记落 UNKNOWN → DEFAULT 档每次召回都弹审批）、
 * 且与其它主 agent 专属工具同样被两层装饰（ToolEventCallback 是 turnId 的来源）。
 *
 * <p>设计稿：{@code docs/superpowers/specs/2026-12-16-code-tui-session-recall-design.md}。
 */
class AgentSessionRecallToolTest {

    static final String RECALL = "conversation_search";

    private static ProviderRegistry dummyRegistry() {
        return new ProviderRegistry(List.of(new DeepSeekProvider("fake-key")));
    }

    @Test
    @DisplayName("主 agent 工具集含 conversation_search")
    void mainAgentToolSet_containsConversationSearch(@TempDir Path root) {
        AgentTools.AgentRuntime rt = AgentTools.build(dummyRegistry(), root, new ConversationState());
        assertTrue(RuntimeToolSet.toolsOf(rt).containsKey(RECALL),
                "主 agent 工具集应含 " + RECALL + "，实际=" + RuntimeToolSet.toolsOf(rt).keySet());
    }

    @Test
    @DisplayName("子 agent 工具集不含 conversation_search（它没有会话记忆可搜）")
    void subagentToolSet_excludesConversationSearch(@TempDir Path root) {
        AgentTools.AgentRuntime rt = AgentTools.build(dummyRegistry(), root, new ConversationState());
        List<String> subNames = rt.subagentRunner().toolNamesForTest();
        assertFalse(subNames.contains(RECALL),
                "子 agent 工具集不应含 " + RECALL + "（其 toolContext 无会话 id，挂了恒返回 unavailable），实际=" + subNames);
        // 防空转：子 agent 确实拿到了共享工具（否则「不含」对空列表也成立、断言无意义）。
        assertTrue(subNames.contains("TodoWrite"),
                "子 agent 应含共享工具（如 TodoWrite），证明读回的列表真实非空，实际=" + subNames);
    }

    @Test
    @DisplayName("权限登记表把 conversation_search 判为 INTERNAL（只读自己的会话日志，无外部副作用）")
    void conversationSearchIsInternalInRegistry() {
        ToolRegistry.Entry entry = ToolRegistry.lookup(RECALL);
        assertEquals(ToolCategory.INTERNAL, entry.category(),
                "未登记会落 UNKNOWN → DEFAULT 档每次召回都弹审批，而它只是读当前会话的日志");
        assertNull(entry.targetField(), "INTERNAL 不按入参提取判定目标");
    }

    @Test
    @DisplayName("conversation_search 与其它主 agent 专属工具同构：外层 PermissionCallback（两层装饰）")
    void conversationSearchIsWrappedLikeOtherMainAgentTools(@TempDir Path root) {
        AgentTools.AgentRuntime rt = AgentTools.build(dummyRegistry(), root, new ConversationState());
        ToolCallback t = RuntimeToolSet.toolsOf(rt).get(RECALL);
        assertInstanceOf(PermissionCallback.class, t,
                "召回工具必须走与 TaskOutput / ListTasks 相同的装饰链：ToolEventCallback 提供 turnId，PermissionCallback 过权限层");
    }
}
