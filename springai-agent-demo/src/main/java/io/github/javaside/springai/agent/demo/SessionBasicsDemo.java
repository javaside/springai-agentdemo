package io.github.javaside.springai.agent.demo;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionAttributes;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 示例 3：会话基础——会话、事件、回合、视图（对应官方文档 Session Memory → Concepts）。
 *
 * <p>这一课不调模型，只用 {@link SessionService} 手工建会话、往日志里追加事件、再读回来：先看清「会话长什么样」，
 * 后面几课（接入 ChatClient、压缩、召回）才看得懂。四个词先用 Java 的话说清：
 * <ul>
 *   <li><b>会话（Session）</b>：一次连续对话的身份，只有 id / 创建时间 / 过期时间 / metadata，<b>不带消息</b>；</li>
 *   <li><b>事件（SessionEvent）</b>：日志的一行。{@code MESSAGE} 事件包一条 user / assistant / tool 消息，多出
 *       id / 所属会话 / 时间戳 / 类型；追加后不可改；</li>
 *   <li><b>回合（turn）</b>：一条用户消息 + 到下一条用户消息之前的全部内容（助手回复、工具调用、工具结果）。
 *       {@link SessionEvent#isTurnStart()} 为真的事件开一个新回合；</li>
 *   <li><b>视图（view）</b>：日志里<b>发给模型的那部分</b>。没有压缩时视图就是整份日志；压缩后由边界点名（示例 6）。</li>
 * </ul>
 *
 * <p>跑完记得住的一句话：<b>会话 = 一份只追加的事件日志；回合 = 一条用户消息到下一条用户消息之前；
 * 视图 = 发给模型的那部分（没压缩时就是整份日志）。</b>
 *
 * <p>官方文档：<a href="https://docs.spring.io/spring-ai/reference/api/session/concepts.html">Session Memory → Concepts</a>。
 */
public class SessionBasicsDemo implements Demo {

    static final String SESSION_ID = "demo-basics";

    static final String OTHER_SESSION_ID = "demo-basics-bob";

    static final String PRINCIPAL = "alice";

    static final String OTHER_PRINCIPAL = "bob";

    private static final DateTimeFormatter CREATED_AT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private static final DateTimeFormatter EXPIRES_AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    @Override
    public String title() {
        return "会话基础：会话、事件、回合、视图";
    }

    @Override
    public int order() {
        return 3;
    }

    @Override
    public void run() {
        ZoneId zone = ZoneId.systemDefault();
        BasicsRun run = play(SessionDemoSupport.newSessions());

        System.out.println(describeSession(run.session(), zone));
        System.out.println("会话（Session）本身不带消息：它只是身份（id / 创建时间 / 过期时间 / metadata）；"
                + "消息存在仓库里，通过 SessionService 读写。\n");

        System.out.println("事件日志（" + run.log().size() + " 条，只追加、不修改）——▶ 标记回合起点（用户消息）：");
        renderLog(run.log(), zone).forEach(System.out::println);
        System.out.println("每条事件（SessionEvent）自带：id（UUID，上面显示前 8 位）、所属会话、时间戳、事件类型（MESSAGE）、"
                + "消息类型（user / assistant / tool）。\n");

        System.out.println("回合（turn）：一条用户消息 + 到下一条用户消息之前的全部内容。上面 " + run.log().size()
                + " 条事件 = " + run.turns().size() + " 个回合：");
        for (int i = 0; i < run.turns().size(); i++) {
            System.out.println("  " + describeTurn(i + 1, run.log(), run.turns().get(i)));
        }
        System.out.println("压缩与过滤都按整回合切：模型永远不会看到「没有结果的工具调用」或「没有提问的回答」（示例 4、6）。\n");

        System.out.println("视图（view）：日志里发给模型的那部分。没有压缩时视图 = 整份日志：");
        System.out.println("  getEvents(id, EventFilter.active()) → " + run.view().size()
                + " 条，与日志一一对应；getActiveMessages(id) → " + run.activeMessages().size() + " 条消息。\n");

        System.out.println("会话属于谁：会话没有 owner 字段，归属是 metadata 里的 principalName"
                + "（SessionAttributes.PRINCIPAL_NAME），用 findByMetadata 按它列出会话。");
        System.out.println("  findByMetadata(principalName, \"" + PRINCIPAL + "\") → " + sessionIds(run.principalSessions()));
        System.out.println("  findByMetadata(principalName, \"" + OTHER_PRINCIPAL + "\")   → "
                + sessionIds(run.otherPrincipalSessions()) + "\n");

        // 异常文案很长（后半段是两种开启方式与文档链接），只给读者看第一句
        String firstSentence = run.systemMessageRejection().substring(0, run.systemMessageRejection().indexOf(". ") + 1);
        System.out.println("试一试：往会话里存一条 SystemMessage → IllegalArgumentException: " + firstSentence);
        System.out.println("  （后半段是两种开启方式与文档链接）");
        System.out.println("  系统提示词是配置不是对话：每次请求从代码给（ChatClient 的 defaultSystem / .system），"
                + "不进会话——示例 5 会看到它确实不在日志里。");
    }

    /**
     * 本课的全部动作：建两个会话、往第一个里追加 3 个回合、读日志与视图、切回合、按归属找会话、试存系统消息。
     *
     * <p>返回过程数据而不是直接打印，是为了让测试能断言「日志几条、回合怎么切、视图等于什么」。
     */
    static BasicsRun play(SessionService sessions) {
        Session session = sessions.create(CreateSessionRequest.builder()
                .id(SESSION_ID)
                .metadata(SessionAttributes.PRINCIPAL_NAME, PRINCIPAL)
                .build());
        appendConversation(sessions, SESSION_ID);
        Session other = sessions.create(CreateSessionRequest.builder()
                .id(OTHER_SESSION_ID)
                .metadata(SessionAttributes.PRINCIPAL_NAME, OTHER_PRINCIPAL)
                .build());

        List<SessionEvent> log = sessions.getEvents(SESSION_ID, EventFilter.all());

        // 系统提示词是配置：默认不允许存进会话。这里故意试一次，把拒绝的理由原样带给读者
        String rejection;
        try {
            sessions.appendMessage(SESSION_ID, new SystemMessage("You are a helpful assistant."));
            rejection = "（没有抛异常——不应发生）";
        }
        catch (IllegalArgumentException ex) {
            rejection = ex.getMessage();
        }

        return new BasicsRun(session, other, log, sessions.getEvents(SESSION_ID, EventFilter.active()),
                sessions.getActiveMessages(SESSION_ID), splitTurns(log),
                sessions.findByMetadata(SessionAttributes.PRINCIPAL_NAME, PRINCIPAL),
                sessions.findByMetadata(SessionAttributes.PRINCIPAL_NAME, OTHER_PRINCIPAL), rejection);
    }

    /**
     * 手工追加 3 个回合共 8 条事件。真实应用里这些 append 由 ChatClient 的会话 advisor 代劳（示例 5）；
     * 这里手写一遍，是为了看清日志里到底存了什么——尤其是带工具调用的回合 2 有 4 条：
     * user → assistant（请求调用）→ tool（结果）→ assistant（最终回答）。
     */
    static void appendConversation(SessionService sessions, String sessionId) {
        // 回合 1：纯问答，2 条
        sessions.appendMessage(sessionId, UserMessage.builder().text("Spring AI 的 Session 是什么？").build());
        sessions.appendMessage(sessionId, AssistantMessage.builder().content("它是一份只追加的事件日志。").build());
        // 回合 2：带一次工具调用，4 条
        sessions.appendMessage(sessionId, UserMessage.builder().text("那它和 ChatMemory 有什么区别？").build());
        sessions.appendMessage(sessionId, AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall("call-1", "function", "searchDocs",
                        "{\"query\":\"ChatMemory vs Session\"}")))
                .build());
        sessions.appendMessage(sessionId, ToolResponseMessage.builder()
                .responses(List.of(new ToolResponseMessage.ToolResponse("call-1", "searchDocs",
                        "ChatMemory 是消息列表；Session 是事件日志，每条带 id / 时间 / 类型。")))
                .build());
        sessions.appendMessage(sessionId, AssistantMessage.builder()
                .content("区别在于：事件只会追加，所以能压缩（示例 6）、能召回（示例 7）。").build());
        // 回合 3：纯问答，2 条
        sessions.appendMessage(sessionId, UserMessage.builder().text("举个例子？").build());
        sessions.appendMessage(sessionId, AssistantMessage.builder().content("比如压缩：只往日志追加一条边界，不改写任何一条。").build());
    }

    /**
     * 按回合切开日志：每个回合起点（用户消息）开一个新组。第一个回合起点之前的事件（如果有）自成一组，
     * 所以调用方拿到的是「若干个事件组」，第一组不一定是完整的回合。
     */
    static List<List<SessionEvent>> splitTurns(List<SessionEvent> log) {
        List<List<SessionEvent>> turns = new ArrayList<>();
        for (SessionEvent event : log) {
            if (turns.isEmpty() || event.isTurnStart()) {
                turns.add(new ArrayList<>());
            }
            turns.get(turns.size() - 1).add(event);
        }
        return turns.stream().map(List::copyOf).toList();
    }

    /** 把整份日志渲染成一行一条：回合起点前加 ▶，其余缩进对齐。 */
    static List<String> renderLog(List<SessionEvent> log, ZoneId zone) {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < log.size(); i++) {
            SessionEvent event = log.get(i);
            lines.add((event.isTurnStart() ? "  ▶ " : "    ") + SessionDemoSupport.describeEvent(i + 1, event, zone));
        }
        return lines;
    }

    /** 一个回合的摘要：在日志里的序号范围、条数、是否含工具调用。 */
    static String describeTurn(int index, List<SessionEvent> log, List<SessionEvent> turn) {
        int first = log.indexOf(turn.get(0)) + 1;
        int last = log.indexOf(turn.get(turn.size() - 1)) + 1;
        boolean toolCall = turn.stream().anyMatch(SessionEvent::hasToolCalls);
        String range = first == last ? "#" + first : "#" + first + "–#" + last;
        return "回合 " + index + "：" + range + "（" + turn.size() + " 条，"
                + (toolCall ? "含一次工具调用：请求 → 结果 → 最终回答" : "纯问答") + "）";
    }

    /** 会话头：id、创建时间、过期时间、metadata——会话只有这些，没有消息。 */
    static String describeSession(Session session, ZoneId zone) {
        String expires = session.expiresAt() == null ? "永不" : EXPIRES_AT.format(session.expiresAt().atZone(zone));
        return String.format("会话 %s：创建于 %s，过期于 %s（服务默认 60 天），metadata=%s", session.id(),
                CREATED_AT.format(session.createdAt().atZone(zone)), expires, session.metadata());
    }

    private static List<String> sessionIds(List<Session> sessions) {
        return sessions.stream().map(Session::id).toList();
    }

    /** 本课的过程数据：两个会话、第一个会话的日志 / 视图 / 活跃消息 / 回合划分、按归属找到的会话、存系统消息被拒的理由。 */
    record BasicsRun(Session session, Session other, List<SessionEvent> log, List<SessionEvent> view,
            List<Message> activeMessages, List<List<SessionEvent>> turns, List<Session> principalSessions,
            List<Session> otherPrincipalSessions, String systemMessageRejection) {
    }

}
