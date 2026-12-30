package io.github.javaside.springai.codetui.agent.session;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionRepository;

import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 文件版 {@link SessionRepository}：多槽 + 惰性。会话事件持久化到 {@code <baseDir>/<sessionId>.json}，一 session 一文件。
 *
 * <p><b>惰性加载（不启动即读）</b>：构造函数<em>不</em>扫盘。只有真正访问某个 session（读/写其 id）时才按需从磁盘
 * 加载那一个文件进内存 map。于是默认启动（新 session id、无文件）根本不碰盘；只有 {@code -c} 选到的「最近一次」
 * 会话才被读入。恢复与否由启动方（{@code CodeTuiApplication}）决定 session id，仓库本身只负责存取。
 *
 * <p><b>内存/版本语义</b>照抄 {@code InMemorySessionRepository}（{@code SessionData{session,events,version}}，
 * compute 原子化、version 每 append/replace +1、写日志三法缺失会话抛 {@link IllegalArgumentException}、
 * {@code getEventVersion}/{@code findEvents} 缺失返 0/空）。每次变更在 compute 内原子写盘（tmp + move），delete 删文件。
 *
 * <p><b>序列化</b>范式同 {@code JdbcSessionRepository}：事件拆 type/content/messageData(tool_calls 或 tool 结果)/metadata/branch，
 * 用 Jackson 3。加载时用 {@link SessionEvents#cleanPrefixLength} 裁掉悬空 {@code assistant(tool_calls)} 尾巴（防硬中断残留导致 400）。
 * 坏文件记日志跳过；所有 IO/错误只写文件日志（slf4j），绝不 stdout（会撕 TUI）。
 */
public final class FileSessionRepository implements HistoryRewritingRepository {

    private static final Logger log = LoggerFactory.getLogger(FileSessionRepository.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Path baseDir;
    private final Map<String, SessionData> store = new ConcurrentHashMap<>();
    // 加载会净化事件，不能把内存对象重新序列化后当作原件来比对。
    private final Map<String, byte[]> diskHashes = new ConcurrentHashMap<>();

    private static byte[] diskHash(String json) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(json.getBytes(StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** <b>内部类型</b>：升 public 仅为跨包装配，勿在 agent 包外依赖。 */
    public FileSessionRepository(Path baseDir) {
        this.baseDir = baseDir;
    }

    // ── SessionRepository：元数据 ────────────────────────────────────────

    @Override
    public Session save(Session session) {
        store.compute(session.id(), (id, existing) -> {
            SessionData base = (existing != null) ? existing : loadFromDisk(id);   // 惰性：保留磁盘上已有事件/版本
            List<SessionEvent> events = (base != null) ? base.events() : List.of();
            long version = (base != null) ? base.version() : 0L;
            SessionData data = new SessionData(session, events, version);
            persist(data);
            return data;
        });
        return session;
    }

    @Override
    public boolean saveIfAbsent(Session session) {
        // compute 内无法直接短路返回，借 absent 标志把「已存在」翻译回 saveIfAbsent 的 false。
        boolean[] absent = { false };
        store.compute(session.id(), (id, existing) -> {
            SessionData base = (existing != null) ? existing : loadFromDisk(id);
            if (base != null) {
                return base;   // 已存在：保持原样
            }
            absent[0] = true;
            SessionData data = new SessionData(session, List.of(), 0L);
            persist(data);
            return data;
        });
        return absent[0];
    }

    @Override
    public Session findById(String sessionId) {   // 官方 2.1.0 契约：可空直接返回 null（不再包 Optional）
        SessionData data = store.computeIfAbsent(sessionId, this::loadFromDisk);   // null 不入 map
        return (data != null) ? data.session() : null;
    }

    @Override
    public List<Session> findByMetadata(String name, String value) {
        // 惰性仓库仅见已加载会话（本地单用户单活动会话，够用）。
        return store.values().stream()
                .filter(d -> value.equals(d.session().metadata().get(name)))
                .map(SessionData::session).toList();
    }

    @Override
    public int deleteExpiredSessions(Instant before) {
        // 官方 2.1.0 把「查过期」并成「删过期」：逐个过期的删（store + 文件），返回删除数。
        List<String> expired = store.values().stream()
                .filter(d -> d.session().expiresAt() != null && d.session().expiresAt().isBefore(before))
                .map(d -> d.session().id()).toList();
        expired.forEach(this::delete);
        return expired.size();
    }

    @Override
    public void delete(String sessionId) {
        store.compute(sessionId, (id, existing) -> {
            deleteFile(id);
            diskHashes.remove(id);
            return null;
        });
    }

    // ── SessionRepository：事件日志 ─────────────────────────────────────

    // 令牌随 USER 元数据穿过 advisor 调度边界；只在本次订阅期间接受一次同会话追加。
    public static final String TURN_TOKEN = "codetui.userTurn";
    private final Map<String, UserAppend> tracking = new ConcurrentHashMap<>();

    public final class UserAppend implements AutoCloseable {
        private final String sessionId;
        private final String token = java.util.UUID.randomUUID().toString();
        private volatile Receipt receipt;
        private volatile boolean failed;

        private UserAppend(String sessionId) { this.sessionId = sessionId; }
        public String token() { return token; }
        public Receipt receipt() { return failed ? null : receipt; }
        public boolean failed() { return failed; }
        private SessionEvent folded;
        private long expectedVersion;

        // 只在活动视图隐藏待发 USER。磁盘和原始日志始终保留原件，直到合并 USER 同一次原子提交。
        public void fold(SessionEvent tail, long version) {
            store.compute(sessionId, (id, data) -> {
                if (data == null || data.version() != version || data.fold() != null || data.events().isEmpty()
                        || data.events().get(data.events().size() - 1) != tail || !id.equals(tail.getSessionId())) {
                    throw new IllegalStateException("待发输入已变化");
                }
                folded = tail;
                expectedVersion = version;
                return new SessionData(data.session(), data.events(), version, this);
            });
        }

        @Override public void close() {
            tracking.remove(token, this);
            if (folded != null) store.computeIfPresent(sessionId, (id, data) -> data.fold() == this
                    ? new SessionData(data.session(), data.events(), data.version()) : data);
        }
    }

    public record Receipt(String id, long version) { }

    public UserAppend trackUser(String sid) {
        var append = new UserAppend(sid);
        tracking.put(append.token, append);
        return append;
    }

    @Override
    public void appendEvent(SessionEvent event) {
        String sessionId = event.getSessionId();
        store.compute(sessionId, (id, existing) -> {
            SessionData base = (existing != null) ? existing : loadFromDisk(id);
            if (base == null) {
                throw new IllegalArgumentException("Session not found: " + sessionId);
            }
            List<SessionEvent> newEvents = new ArrayList<>(base.events());
            newEvents.add(event);
            SessionData data = base.withEvents(newEvents);
            if (event.hasMessage() && event.getMessage() instanceof UserMessage user
                    && user.getMetadata().get(TURN_TOKEN) instanceof String token) {
                UserAppend append = tracking.get(token);
                if (append == null || !id.equals(append.sessionId) || append.receipt != null || append.failed) {
                    if (append != null) append.failed = true;
                    throw new IllegalStateException("无法唯一关联用户输入");
                }
                try {
                    if (append.folded != null) {
                        int tail = base.events().size() - 1;
                        if (base.fold() != append || base.version() != append.expectedVersion || tail < 0
                                || base.events().get(tail) != append.folded) {
                            throw new IllegalStateException("待发输入已变化");
                        }
                        newEvents.remove(tail);
                    }
                    persist(data, true);
                    append.receipt = new Receipt(event.getId(), data.version());
                } catch (RuntimeException failure) {
                    append.failed = true;
                    throw failure;
                }
            } else {
                persist(data);
            }
            return data;
        });
    }

    @Override
    public boolean appendEvents(String sessionId, List<SessionEvent> events, long expectedVersion) {
        // 官方 2.1.0 压缩流走这里：boundary+summary 以乐观锁追加，与并发 append 竞争时返回 false 由调用方 rebase。
        boolean[] success = { false };
        store.compute(sessionId, (id, existing) -> {
            SessionData base = (existing != null) ? existing : loadFromDisk(id);
            if (base == null) {
                throw new IllegalArgumentException("Session not found: " + sessionId);
            }
            if (base.version() != expectedVersion) {
                return base;               // CAS 未命中：不变，success 保持 false
            }
            success[0] = true;
            List<SessionEvent> newEvents = new ArrayList<>(base.events());
            var fold = base.fold();
            if (fold != null && !events.isEmpty() && EventType.COMPACTION.equals(events.get(0).getType())) {
                // 官方边界按不含待发尾项的前缀计算；将原件排在整组摘要后，不能改变覆盖范围。
                newEvents.remove(newEvents.size() - 1);
                newEvents.addAll(events);
                newEvents.add(fold.folded);
                var data = new SessionData(base.session(), newEvents, expectedVersion + 1, fold);
                persist(data, true);
                fold.expectedVersion = data.version();
                return data;
            }
            newEvents.addAll(events);
            SessionData data = base.withEvents(newEvents);
            persist(data, true);
            return data;
        });
        return success[0];
    }

    @Override
    public void replaceEvents(String sessionId, List<SessionEvent> events) {
        store.compute(sessionId, (id, existing) -> {
            SessionData base = (existing != null) ? existing : loadFromDisk(id);
            if (base == null) {
                throw new IllegalArgumentException("Session not found: " + sessionId);
            }
            SessionData data = base.withEvents(List.copyOf(events));
            persist(data);
            return data;
        });
    }

    @Override
    public boolean replaceEvents(String sessionId, List<SessionEvent> events, long expectedVersion) {
        boolean[] success = { false };
        store.compute(sessionId, (id, existing) -> {
            SessionData base = (existing != null) ? existing : loadFromDisk(id);
            if (base == null) {
                throw new IllegalArgumentException("Session not found: " + sessionId);
            }
            if (base.version() != expectedVersion) {
                return base;               // CAS 未命中：不变，success 保持 false
            }
            success[0] = true;
            SessionData data = base.withEvents(List.copyOf(events));
            persist(data, true);
            return data;
        });
        return success[0];
    }

    @Override
    public long getEventVersion(String sessionId) {
        SessionData data = store.computeIfAbsent(sessionId, this::loadFromDisk);
        return (data != null) ? data.version() : 0L;
    }

    @Override
    public List<SessionEvent> findEvents(String sessionId, EventFilter filter) {
        SessionData data = store.computeIfAbsent(sessionId, this::loadFromDisk);
        if (data == null) {
            return List.of();
        }
        if (!filter.activeView()) {
            return filter.apply(data.events());
        }
        // 先在同一版本的完整活动视图配对；类型过滤或窗口截断本身就可能制造孤儿。
        var history = data.fold() == null ? data.events() : data.events().subList(0, data.events().size() - 1);
        var active = ActiveToolRepair.repair(history, EventFilter.active().apply(history));
        return filter.toBuilder().activeView(false).build().apply(active);
    }

    /** 元数据 + 事件日志 + 单调 version 捆绑（同 InMemory 的私有模型）。 */
    private record SessionData(Session session, List<SessionEvent> events, long version, UserAppend fold) {
        SessionData(Session session, List<SessionEvent> events, long version) {
            this(session, events, version, null);
        }
        SessionData withEvents(List<SessionEvent> newEvents) {
            return new SessionData(this.session, newEvents, this.version + 1);
        }
    }

    // ── fork（/resume 面板 f 键与 /fork 命令；与 latestSessionId 一样属启动/面板侧扩展） ──

    /**
     * 分叉：把 sourceId 的已净化事件复制到一个新会话 id 下，返回新 id；源不存在或事件为空返回 empty。
     *
     * <p>刻意走本仓库 API 而非 {@code Files.copy}：直接复制文件会绕过 store，且每条事件的
     * {@code sessionId} 字段还指向源——必须逐条重写为新 id，否则 fork 出的会话加载后事件自报的
     * id 与所在文件对不上。userId/metadata 复制源会话（那是「谁在哪个项目」的事实，不随分叉变），
     * 仅换 id 与 createdAt。
     */
    public Optional<String> fork(String sourceId) {
        List<SessionEvent> events = findEvents(sourceId, EventFilter.all());
        if (events.isEmpty()) {
            return Optional.empty();
        }
        Session source = findById(sourceId);
        if (source == null) {
            return Optional.empty();
        }
        String newId = SessionIds.newId();
        Session forked = Session.builder()
                .id(newId)
                .createdAt(Instant.now())
                .expiresAt(null)
                .metadata(source.metadata() == null ? Map.of() : source.metadata())
                .build();
        save(forked);
        replaceEvents(newId, events.stream().map(e -> retarget(e, newId)).toList());
        return Optional.of(newId);
    }

    /** 事件不可变，重写 sessionId 只能整体重建（其余字段原样保留）。 */
    private static SessionEvent retarget(SessionEvent e, String sessionId) {
        SessionEvent.Builder b = SessionEvent.builder()
                .id(e.getId()).sessionId(sessionId).timestamp(e.getTimestamp())
                .type(e.getType());   // 压缩 boundary 等非 MESSAGE 事件也要活着进新会话（payload 一并带走）
        if (e.getPayload() != null && !e.getPayload().isEmpty()) {
            b.payload(e.getPayload());
        }
        if (e.hasMessage()) {
            b.message(e.getMessage());
        }
        if (e.getMetadata() != null) {
            b.metadata(e.getMetadata());
        }
        return b.build();
    }

    // ── 静态：给启动方选「最近一次」会话（-c）──────────────────────────────

    /** 目录下最后修改时间最新的会话文件对应的 sessionId（文件名去掉 .json）；无则空。仅扫文件名/时间，不解析全文。 */
    public static Optional<String> latestSessionId(Path baseDir) {
        if (!Files.isDirectory(baseDir)) {
            return Optional.empty();
        }
        try (Stream<Path> files = Files.list(baseDir)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .max(Comparator.comparingLong(FileSessionRepository::lastModifiedMillis))
                    .map(FileSessionRepository::stem);
        } catch (IOException e) {
            log.warn("扫描会话目录失败 {}：{}", baseDir, e.toString());
            return Optional.empty();
        }
    }

    private static long lastModifiedMillis(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    private static String stem(Path p) {
        String name = p.getFileName().toString();
        return name.substring(0, name.length() - ".json".length());
    }

    // ── 惰性加载单个会话 ─────────────────────────────────────────────────

    /** 从磁盘加载一个会话（含加载即裁悬空）；文件不存在或损坏 → 返回 {@code null}（视为不存在）。 */
    private SessionData loadFromDisk(String sessionId) {
        Path file = fileFor(sessionId);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            PersistedSession dto = MAPPER.readValue(json, PersistedSession.class);
            Session session = Session.builder()
                    .id(dto.id())
                    .createdAt(parseInstant(dto.createdAt()))
                    .expiresAt(dto.expiresAt() == null ? null : parseInstant(dto.expiresAt()))
                    .metadata(dto.metadata() == null ? Map.of() : dto.metadata())
                    .build();
            List<SessionEvent> events = new ArrayList<>();
            for (PersistedEvent pe : nullToEmpty(dto.events())) {
                events.add(toEvent(pe));
            }
            // 加载即净化成 API 合法序列：裁掉尾部悬空 tool_calls，并丢掉孤儿 tool 结果（否则恢复会话首个请求 400）。
            // 内存态即可，下次变更自然回写。
            events = SessionEvents.sanitize(events);
            if (!sessionId.equals(session.id())) throw new IllegalStateException("会话标识不匹配");
            diskHashes.put(sessionId, diskHash(json));
            return new SessionData(session, List.copyOf(events), dto.version());
        } catch (RuntimeException | IOException e) {
            log.warn("跳过损坏的会话文件 {}：{}", file, e.toString());
            return null;   // 坏文件视为不存在，不崩
        }
    }

    // ── 持久化 ──────────────────────────────────────────────────────────

    /** 把一个会话原子写盘（临时文件 + rename）。IO 失败尽力而为：记日志并吞掉，不中断回合、不写 stdout。 */
    private void persist(SessionData data) {
        persist(data, false);
    }

    // CAS 写入的返回值代表已提交；在 compute 内抛错才能阻止新版本发布。
    private void persist(SessionData data, boolean strict) {
        try {
            Files.createDirectories(baseDir);
            String json = MAPPER.writeValueAsString(toDto(data));
            Path file = fileFor(data.session().id());
            Path tmp = baseDir.resolve(file.getFileName().toString() + ".tmp");
            // 既有临时路径可能指向原件，不能截断或清理不属于本次写入的文件。
            Files.createFile(tmp);
            try {
                Files.writeString(tmp, json, StandardCharsets.UTF_8, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                var expected = diskHashes.get(data.session().id());
                if (expected == null ? !Files.notExists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                        : !Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                        || !java.util.Arrays.equals(expected, diskHash(Files.readString(file)))) {
                    throw new IOException("无法确认磁盘原件未变，拒绝覆盖");
                }
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                diskHashes.put(data.session().id(), diskHash(json));
            } catch (IOException | RuntimeException failure) {
                Files.deleteIfExists(tmp);
                throw failure;
            }
        } catch (RuntimeException | IOException e) {
            log.warn("持久化会话 {} 失败：{}", data.session().id(), e.toString());
            if (strict) throw new IllegalStateException("持久化会话失败，请检查会话目录", e);
        }
    }

    private void deleteFile(String sessionId) {
        try {
            Files.deleteIfExists(fileFor(sessionId));
        } catch (IOException e) {
            log.warn("删除会话文件 {} 失败：{}", sessionId, e.toString());
        }
    }

    private Path fileFor(String sessionId) {
        String safe = sessionId.replaceAll("[^A-Za-z0-9._-]", "_");
        return baseDir.resolve(safe + ".json");
    }

    // ── DTO ⇄ 领域对象 ─────────────────────────────────────────────────

    private static PersistedSession toDto(SessionData data) {
        Session s = data.session();
        List<PersistedEvent> events = data.events().stream().map(FileSessionRepository::toDto).toList();
        // userId/branch 组件仅为读旧文件兼容保留（官方 2.1.0 的 Session/SessionEvent 已无这两个概念），新写恒 null。
        return new PersistedSession(s.id(), null,
                s.createdAt().toString(),
                s.expiresAt() == null ? null : s.expiresAt().toString(),
                s.metadata(), data.version(), events);
    }

    private static PersistedEvent toDto(SessionEvent e) {
        // 官方 2.1.0 引入非 MESSAGE 事件（压缩 boundary：EventType.COMPACTION + payload、无消息）。
        // 普通消息事件沿用 messageType 驱动的旧格式（旧文件零迁移）；boundary 走 eventType/payload 分支。
        String eventType = (e.getType() == null || e.getType() == EventType.MESSAGE) ? null : e.getType().name();
        String messageType = null;
        Message m = null;
        List<ToolCallDto> toolCalls = null;
        List<ToolResponseDto> toolResponses = null;
        if (eventType == null) {
            m = e.getMessage();
            messageType = m.getMessageType().name();
            if (m instanceof AssistantMessage am && am.hasToolCalls()) {
                toolCalls = am.getToolCalls().stream()
                        .map(tc -> new ToolCallDto(tc.id(), tc.type(), tc.name(), tc.arguments())).toList();
            } else if (m instanceof ToolResponseMessage trm) {
                toolResponses = trm.getResponses().stream()
                        .map(tr -> new ToolResponseDto(tr.id(), tr.name(), tr.responseData())).toList();
            }
        }
        return new PersistedEvent(e.getId(), e.getSessionId(), e.getTimestamp().toString(),
                messageType, m == null ? null : m.getText(), toolCalls, toolResponses, e.getMetadata(), null,
                eventType, e.getPayload());
    }

    private static SessionEvent toEvent(PersistedEvent pe) {
        SessionEvent.Builder b = SessionEvent.builder()
                .id(pe.id())
                .sessionId(pe.sessionId())
                .timestamp(parseInstant(pe.timestamp()));
        if (pe.eventType() != null) {   // 非 MESSAGE 事件（如压缩 boundary）：type+payload，无消息
            b.type(EventType.of(pe.eventType()));
            if (pe.payload() != null) {
                b.payload(pe.payload());
            }
        } else {
            b.message(toMessage(pe));
        }
        if (pe.metadata() != null) {
            b.metadata(pe.metadata());
        }
        return b.build();
    }

    /** 按 messageType 重建消息（同 JdbcSessionRepository.toMessage）。 */
    private static Message toMessage(PersistedEvent pe) {
        MessageType type = MessageType.valueOf(pe.messageType());
        String content = pe.content() == null ? "" : pe.content();
        return switch (type) {
            case USER -> new UserMessage(content);
            case SYSTEM -> new SystemMessage(content);
            case ASSISTANT -> {
                List<ToolCallDto> tcs = pe.toolCalls();
                if (tcs == null || tcs.isEmpty()) {
                    yield new AssistantMessage(content);
                }
                List<AssistantMessage.ToolCall> calls = tcs.stream()
                        .map(d -> new AssistantMessage.ToolCall(d.id(), d.type(), d.name(), d.arguments())).toList();
                yield AssistantMessage.builder().content(content).toolCalls(calls).build();
            }
            case TOOL -> {
                List<ToolResponseDto> trs = nullToEmpty(pe.toolResponses());
                List<ToolResponseMessage.ToolResponse> responses = trs.stream()
                        .map(d -> new ToolResponseMessage.ToolResponse(d.id(), d.name(), d.responseData())).toList();
                yield ToolResponseMessage.builder().responses(responses).build();
            }
        };
    }

    private static Instant parseInstant(String iso) {
        return (iso == null || iso.isBlank()) ? Instant.EPOCH : Instant.parse(iso);
    }

    private static <T> List<T> nullToEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }

    // ── 持久化 DTO（Jackson 3 记录）───────────────────────────────────────

    record PersistedSession(String id, String userId, String createdAt, String expiresAt,
                            Map<String, Object> metadata, long version, List<PersistedEvent> events) {}

    /**
     * eventType/payload 是 2.1.0 官方 session 升级后新增的分支（压缩 boundary 无消息，靠
     * {@code EventType.COMPACTION} + payload 还原视图）；为 null 即旧格式普通消息事件，旧文件零迁移。
     */
    record PersistedEvent(String id, String sessionId, String timestamp, String messageType, String content,
                          List<ToolCallDto> toolCalls, List<ToolResponseDto> toolResponses,
                          Map<String, Object> metadata, String branch,
                          String eventType, Map<String, Object> payload) {}

    record ToolCallDto(String id, String type, String name, String arguments) {}

    record ToolResponseDto(String id, String name, String responseData) {}
}
