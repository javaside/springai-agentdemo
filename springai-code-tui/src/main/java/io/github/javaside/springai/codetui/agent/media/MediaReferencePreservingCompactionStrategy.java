package io.github.javaside.springai.codetui.agent.media;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.compaction.CompactionRequest;
import org.springframework.ai.session.compaction.CompactionResult;
import org.springframework.ai.session.compaction.CompactionStrategy;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 装饰任意 {@link CompactionStrategy}：把<b>被摘要掉的</b>事件里的文件/图片引用逐字捞出来，
 * 作为一份「会话附件清单」插回压缩结果的最前面。
 *
 * <p><b>它修的是什么</b>：会话里图片永远只以结构化引用块的形式存在，模型想看某张图就
 * {@code Read} 引用里的 {@code path}——<b>path 是唯一的寻址依据</b>。而压缩会把更早的事件
 * 交给 LLM 摘要，于是那些引用块几乎必然被改写成「用户提供了三张截图」之类的自然语言：
 * sha 路径一丢，图还躺在磁盘上，模型和用户却再也寻址不到了。清单把寻址信息<b>绕过 LLM</b>
 * 逐字搬运过去，摘要怎么改写都不影响它。
 *
 * <p><b>三条关键设计</b>：
 * <ol>
 *   <li><b>从 {@link CompactionResult#coveredEvents()} 捞，不是从 {@link CompactionRequest#events()}</b>。
 *       没被压掉的引用<b>还在原处</b>，从请求侧捞会把它们再列一遍——清单于是随每次压缩膨胀，
 *       而且和原文说的是同一件事。</li>
 *   <li><b>清单事件必须带 {@link VisionMaterializer#SYNTHETIC_KEY} 标记</b>。它是一条新造的
 *       user 消息；不标记的话，某些压缩形态下（清单插在最前、其后再无真实 user 消息）它会成为
 *       「最后一条非合成 UserMessage」，把出站兑现的<b>回合锚点带偏</b>——此后当轮一张图都不兑现，
 *       不报错不崩，只是答得变差。标记写在 <b>Message</b> 的 metadata 上，因为
 *       {@link VisionMaterializer#isSynthetic(Message)} 判的是消息不是事件。</li>
 *   <li><b>保留最近的、丢弃最早的，并如实说明丢了多少</b>。不封顶的话，长会话里这张清单自己
 *       就成了新的上下文问题；而丢了不说，模型会以为清单是全集，把「找不到就是没有过」当真。</li>
 * </ol>
 *
 * <p><b>为什么不用 {@link FileReferenceParser}</b>：那个解析器要求文件<b>真实存在</b>且在 root 内
 * ——它是兑现前的安全边界，严格是对的。但压缩场景下我们只是在<b>搬运文本</b>，不读任何字节：
 * artifact 可能已被 GC 清掉，可把它列进清单仍有价值（至少告诉模型「曾经有过、现在取不到了」）。
 * 故这里自己做一次宽松的字段提取。宽松<b>不等于不设防</b>：值仍要清洗控制字符，否则一个含换行的
 * 文件名就能往清单正文里注入伪造的行。
 */
public final class MediaReferencePreservingCompactionStrategy implements CompactionStrategy {

    /** 清单保留的引用条数上限——不封顶的话，长会话里这张清单自己就成了新的上下文问题。 */
    public static final int MAX_MANIFEST_ENTRIES = 20;

    /** 与自动窗口预留共用，包含抬头、换行和省略提示。 */
    public static final int MAX_MANIFEST_TOKENS = 16_000;
    private static final JTokkitTokenCountEstimator TOKENS = new JTokkitTokenCountEstimator();

    /** 仅限制展示字段，不截断寻址路径。 */
    private static final int MAX_FIELD_CHARS = 80;

    public static final String MANIFEST_HEADER =
            "[会话附件清单] 以下文件/图片在更早的对话中出现过，仍可用 Read 查看：";

    /** 字段缺失时的占位——留空会让列对不齐，读的人分不清是缺值还是错位。 */
    private static final String ABSENT = "-";
    // 各列已清洗控制字符，制表符可无歧义分隔含空格的路径。
    private static final String PATH_MARKER = "\tpath: ";

    private final CompactionStrategy delegate;

    public MediaReferencePreservingCompactionStrategy(CompactionStrategy delegate) {
        if (delegate == null) throw new IllegalArgumentException("delegate must not be null");
        this.delegate = delegate;
    }

    @Override
    public CompactionResult compact(CompactionRequest request) {
        CompactionResult r = delegate.compact(request);
        List<String> lines = harvest(r.coveredEvents());
        if (lines.isEmpty()) return r;   // 纯 no-op：没有引用被压掉就什么都不塞，别拿空清单占上下文
        // 官方 2.1.0 的 CompactionResult 是 covered/pinned/preserved + summary(List<Message>)：
        // 清单并入 summary 尾部——toEvents 会把它与摘要一起包装成 synthetic 事件追加，
        // 落在 preserved 窗口之前，与旧「插在摘要后」的位置语义一致。
        List<Message> summary = new ArrayList<>(r.summary());
        summary.add(manifestMessage(lines));
        // 计数原样透传：coveredEventCount() 由 coveredEvents 长度算出、tokensEstimatedSaved 是 delegate 的账，
        // 这里既没归档也没省 token，改任何一个都是编造。
        return new CompactionResult(r.coveredEvents(), r.pinnedEvents(), r.preservedEvents(),
                List.copyOf(summary), r.tokensEstimatedSaved(), r.strategy());
    }

    /** 供装配处/测试穿透装饰链。 */
    public CompactionStrategy delegate() {
        return delegate;
    }

    /**
     * 从被归档的事件里捞出全部引用，渲染成清单行；已按 {@code path} 去重、按出现顺序保留最近的
     * {@link #MAX_MANIFEST_ENTRIES} 条。返回空表表示无需插清单。
     *
     * <p>末行可能是一句「另有 N 个更早的附件已不可寻址」——它也算一行，但不占条数配额。
     */
    private List<String> harvest(List<SessionEvent> archived) {
        // path → 清单行。LinkedHashMap 保出现顺序：同一 path 出现多次只留第一次那条，
        // 后面重复的既不改内容也不该把它顶到队尾（顶了会让「保留最近」的语义变成「保留最后提及」）。
        Map<String, String> byPath = new LinkedHashMap<>();
        if (archived != null) {
            for (SessionEvent ev : archived) {
                if (ev == null) continue;
                for (String text : addressableTexts(ev.getMessage())) {
                    // 前次清单已经不是引用块。只继承官方标记的合成事件，避免把用户仿写的清单当附件。
                    if (ev.isSynthetic() && text.startsWith(MANIFEST_HEADER + "\n")) {
                        for (String line : text.split("\n")) {
                            int marker = line.indexOf(PATH_MARKER);
                            if (marker >= 0) {
                                byPath.putIfAbsent(line.substring(marker + PATH_MARKER.length()), line);
                            } else if (line.startsWith("  ") && !line.startsWith("  （另有 ")) {
                                // 旧清单是空格对齐的四列，路径也可能含空格，只能按原行继承。
                                byPath.putIfAbsent(line, line);
                            }
                        }
                    } else {
                        collectBlocks(text, byPath);
                    }
                }
            }
        }
        if (byPath.isEmpty()) return List.of();

        List<String> rows = new ArrayList<>(byPath.values());
        int start = Math.max(0, rows.size() - MAX_MANIFEST_ENTRIES);
        List<String> recent = new ArrayList<>(rows.subList(start, rows.size()));
        if (start > 0) recent.add("  （另有 " + start + " 个更早的附件已不可寻址）");
        if (TOKENS.estimate(manifestText(recent)) <= MAX_MANIFEST_TOKENS) return recent;

        // 路径不可截断。按新到旧试放整行，跳过超长行后仍给其他引用机会；提示也要一起计费。
        List<String> kept = new ArrayList<>();
        kept.add(omissionNotice(rows.size()));
        for (int i = rows.size() - 1; i >= start; i--) {
            List<String> candidate = new ArrayList<>(kept);
            candidate.add(0, rows.get(i));
            int entryCount = candidate.size() - 1; // 最后一行是省略提示，不是附件
            candidate.set(entryCount, omissionNotice(rows.size() - entryCount));
            if (TOKENS.estimate(manifestText(candidate)) <= MAX_MANIFEST_TOKENS) kept = candidate;
        }
        return kept;
    }

    private String omissionNotice(int count) {
        return "  （另有 " + count + " 个附件因清单预算限制未列出）";
    }

    /**
     * 一条事件里<b>可寻址</b>的文本片段：只认 {@link UserMessage} 正文与
     * {@link ToolResponseMessage} 的 responseData。
     *
     * <p>跳过 {@code AssistantMessage} 的理由和 {@link VisionMaterializer} 一样：模型看得见引用格式，
     * 可能在自己的回复里照抄或臆造一段；把它复述的假引用列进清单，等于让模型给自己发一个假的寻址承诺。
     */
    private List<String> addressableTexts(Message m) {
        if (m instanceof UserMessage) {
            String t = m.getText();
            return t == null ? List.of() : List.of(t);
        }
        if (m instanceof ToolResponseMessage) {
            List<String> out = new ArrayList<>();
            for (ToolResponseMessage.ToolResponse tr : ((ToolResponseMessage) m).getResponses()) {
                if (tr.responseData() != null) out.add(tr.responseData());
            }
            return out;
        }
        return List.of();
    }

    /** 扫出文本里的每个引用块，解析后按 path 记入 {@code byPath}（首次出现者胜）。 */
    private void collectBlocks(String text, Map<String, String> byPath) {
        if (text == null) return;
        int from = 0;
        while (true) {
            int open = text.indexOf(FileReference.OPEN, from);
            if (open < 0) return;
            int close = text.indexOf(FileReference.CLOSE, open);
            if (close < 0) return;
            int end = close + FileReference.CLOSE.length();
            Map<String, String> f = fields(text.substring(open, end));
            String path = f.get("path");
            // path 是唯一的寻址依据，缺了这行这块引用列出来也没用。
            if (path != null && !path.isBlank()) {
                byPath.putIfAbsent(path, row(f, path));
            }
            from = end;
        }
    }

    /**
     * 宽松字段提取：{@code key: value} 行照单收下，同名重复取<b>首个</b>。
     *
     * <p>这里和 {@link FileReferenceParser} 的「同名重复即整块丢弃」故意不同：那边解析结果会去读磁盘，
     * 歧义必须拒；这边只是抄一行给人和模型看，为一处歧义把整条附件从清单里抹掉，代价明显更大。
     */
    private Map<String, String> fields(String block) {
        Map<String, String> f = new HashMap<>();
        for (String line : block.split("\n")) {
            int colon = line.indexOf(": ");
            if (colon > 0) {
                f.putIfAbsent(line.substring(0, colon).trim(), line.substring(colon + 2).trim());
            }
        }
        return f;
    }

    /** 渲染一条清单行：name / mime_type / dimensions / path 四列。 */
    private String row(Map<String, String> f, String path) {
        String name = f.get("name");
        if (name == null || name.isBlank()) {
            // 没有 name 就退回 path 的末段：sha 文件名不可读，但总比一个 "-" 强。
            int slash = path.lastIndexOf('/');
            name = slash >= 0 ? path.substring(slash + 1) : path;
        }
        return "  " + pad(clean(name), 24)
                + " " + pad(clean(f.get("mime_type")), 12)
                + " " + pad(clean(f.get("dimensions")), 12)
                + PATH_MARKER + MediaArtifact.sanitizeName(path); // 路径可能包含完整 SHA，不能按显示列截断
    }

    /**
     * 清洗一个字段值：控制字符换成 {@code _}，超长截断。
     *
     * <p><b>控制字符这一步是防线不是美化</b>：{@code name} 全链路未清洗过的那一路就是磁盘文件名，
     * 而 Unix 文件名可以含换行——不洗，一个叫 {@code "a\n  fake.png  image/png"} 的文件就能往清单里
     * 注入一整条伪造的附件。
     */
    private String clean(String v) {
        if (v == null || v.isBlank()) return ABSENT;
        String s = MediaArtifact.sanitizeName(v);
        return s.length() <= MAX_FIELD_CHARS ? s : s.substring(0, MAX_FIELD_CHARS - 1) + "…";
    }

    private String pad(String s, int width) {
        if (s.length() >= width) return s;
        return s + " ".repeat(width - s.length());
    }

    private String manifestText(List<String> lines) {
        return MANIFEST_HEADER + "\n" + String.join("\n", lines);
    }

    /**
     * 造清单消息（官方 2.1.0 起清单并入 summary，不再自建 SessionEvent——sessionId 与 synthetic
     * 事件标记都由 {@code CompactionResult.toEvents} 统一落）。
     */
    private Message manifestMessage(List<String> lines) {
        // ★ 标记写在 Message 上：VisionMaterializer.isSynthetic 判的是消息，不是事件。
        return UserMessage.builder()
                .text(manifestText(lines))
                .metadata(Map.of(VisionMaterializer.SYNTHETIC_KEY, true))
                .build();
    }
}
