package io.github.javaside.springai.agent.demo;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 会话课程（示例 3–8）共用的接线与渲染：建一个内存会话服务、带会话 advisors 发一轮请求、把一条事件渲染成一行。
 *
 * <p>advisors 一律按请求传入，不挂到共享 ChatClient 的 defaultAdvisors 上：会话记忆 advisor 要求每个请求
 * 都带会话 id，漏了会直接抛 IllegalStateException，挂成默认会让其它示例全部失败。
 */
final class SessionDemoSupport {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    /** 正文最多显示这么多字符：真机上模型的回答动辄几段，日志里一条事件要仍然占一行。 */
    private static final int MAX_TEXT = 60;

    private SessionDemoSupport() {
    }

    /** 内存仓库的会话服务：进程退出即丢（落库见 springai-boot-demo 的会话落库示例）。 */
    static SessionService newSessions() {
        return DefaultSessionService.builder()
                .sessionRepository(InMemorySessionRepository.builder().build())
                .build();
    }

    /**
     * 带会话 id 发一轮请求，返回回答文本。
     *
     * @param advisors 本轮的会话 advisors（{@link SessionAdvisors#builder} 的产物）
     * @param tools    本轮注册的工具对象，可以为空
     */
    static String ask(ChatClient chatClient, List<Advisor> advisors, String sessionId, String userText,
            Object... tools) {
        ChatClient.ChatClientRequestSpec request = chatClient.prompt()
                .user(userText)
                .advisors(advisors)
                .advisors(SessionAdvisors.session(sessionId));
        if (tools.length > 0) {
            request = request.tools(tools);
        }
        // CallResponseSpec 的每个取值方法都会重走一遍 advisor 链（链是有状态的）：只取一次，存成变量
        return request.call().content();
    }

    /** 把一条事件渲染成日志里的一行：序号、角色、id 前 8 位、时间、正文。 */
    static String describeEvent(int index, SessionEvent event, ZoneId zone) {
        String time = TIME.format(event.getTimestamp().atZone(zone));
        String id = event.getId().length() > 8 ? event.getId().substring(0, 8) : event.getId();
        if (!event.hasMessage()) {
            // 压缩边界这类事件不带消息：对它调 getMessage() / getMessageType() 会抛 IllegalStateException
            return String.format("#%d  %-9s  %-8s  %s", index, event.getType(), id, time);
        }
        return String.format("#%d  %-9s  %-8s  %s  %s", index, event.getMessageType().getValue(), id, time,
                body(event));
    }

    /** 「#5 #6 #7 #8」：每条事件在整份日志里的序号（1 起），序号之间用一个空格分开。 */
    static String positions(List<SessionEvent> log, List<SessionEvent> events) {
        return events.stream().map(e -> "#" + (log.indexOf(e) + 1)).collect(Collectors.joining(" "));
    }

    private static String body(SessionEvent event) {
        Message message = event.getMessage();
        // 助手「请求调用工具」的消息：正文通常为空，真正的内容在工具调用里
        if (message instanceof AssistantMessage assistant && assistant.hasToolCalls()) {
            return assistant.getToolCalls().stream()
                    .map(call -> "🔧 " + call.name() + "(" + call.arguments() + ")")
                    .collect(Collectors.joining(" "));
        }
        // 工具「返回结果」的消息：getText() 是空串，内容在各条返回里
        if (message instanceof ToolResponseMessage toolResult) {
            String data = clean(toolResult.getResponses().stream()
                    .map(ToolResponseMessage.ToolResponse::responseData)
                    .collect(Collectors.joining(" ")));
            return data.length() > 40 ? data.substring(0, 40) + "…" : data;
        }
        return truncate(clean(message.getText()));
    }

    private static String clean(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").trim();
    }

    private static String truncate(String s) {
        return s.length() > MAX_TEXT ? s.substring(0, MAX_TEXT) + "…" : s;
    }

}
