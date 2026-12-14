package io.github.javaside.springai.codetui.agent.skill;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/**
 * SkillEnablementStore —— 技能启用 / 禁用状态的落盘：{@code <root>/.codetui/skills.json}，形如
 * {@code {"version":1,"disabled":["hyperframes","brainstorming"]}}。
 *
 * <p><b>只记禁用名单</b>：启用是缺省态，目录里新增的技能天然可用，不必为每个技能写一条状态。
 * 名字以 frontmatter {@code name} 为准、大小写敏感；<b>不校验</b>名字是否仍在磁盘上（目录可能暂时不在，
 * 陈旧条目无害——它只是匹配不到任何技能）。
 *
 * <p><b>仅项目级</b>（与 {@code model.json} / {@code thinking.json} 同一套约定）：禁用哪些技能随项目走，
 * 不做用户层合并。结构照 {@code agent.thinking.ThinkingConfigStore}：读侧非法 → WARN + 按无配置处理、
 * <b>原文件不动</b>；写侧 tmp + 原子移动，失败 WARN + 返回 false、内存态保留（仅本次运行生效）。
 * 与 {@code permissions.json} 不同，这里<b>不</b>做 {@code copyPosixPermissions}——它不是授权文件。
 */
public final class SkillEnablementStore {

    private static final Logger log = LoggerFactory.getLogger(SkillEnablementStore.class);
    private static final int VERSION = 1;
    private static final ObjectMapper MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    private final Path file;                      // null = 仅内存（测试 / root 为 null）
    private final LinkedHashSet<String> disabled = new LinkedHashSet<>();   // 插入序：文件可读性稳定

    private SkillEnablementStore(Path file, Set<String> disabled) {
        this.file = file;
        this.disabled.addAll(disabled);
    }

    /** 仅内存、不落盘：{@link #save()} 恒 true。 */
    public static SkillEnablementStore inMemory() {
        return new SkillEnablementStore(null, Set.of());
    }

    /**
     * 从 {@code <root>/.codetui/skills.json} 装载。文件缺失 → 空且静默；内容非法 → WARN + 空（原文件不动）。
     *
     * @param root 项目根目录；{@code null} 等价 {@link #inMemory()}
     */
    public static SkillEnablementStore load(Path root) {
        if (root == null) {
            return inMemory();
        }
        Path file = fileFor(root);
        if (!Files.isRegularFile(file)) {
            return new SkillEnablementStore(file, Set.of());
        }
        try {
            return new SkillEnablementStore(file, parse(Files.readString(file)));
        } catch (Exception e) {
            log.warn("技能启停配置 {} 不是合法配置（{}），本次按全部启用处理。", file, e.getMessage());
            return new SkillEnablementStore(file, Set.of());
        }
    }

    public static Path fileFor(Path root) {
        return root.resolve(".codetui").resolve("skills.json");
    }

    /** 当前禁用名单（不可变、保持插入序）。 */
    public synchronized Set<String> disabled() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(disabled));
    }

    /**
     * 标记 / 取消标记一个禁用项。
     *
     * @return 是否发生了变化（已是目标状态返回 false——调用方据此决定要不要重扫与落盘）
     * @throws IllegalArgumentException 技能名为空白
     */
    public synchronized boolean setDisabled(String name, boolean disabled) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("技能名不能为空");
        }
        return disabled ? this.disabled.add(name) : this.disabled.remove(name);
    }

    /** 落盘；仅内存实例恒 true。IO 失败只 WARN 并返回 false，内存态不动（仅本次运行生效）。 */
    public synchronized boolean save() {
        if (file == null) {
            return true;
        }
        Path tmp = null;
        try {
            Files.createDirectories(file.getParent());
            ObjectNode document = MAPPER.createObjectNode();
            document.put("version", VERSION);
            ArrayNode names = document.putArray("disabled");
            disabled.forEach(names::add);
            tmp = file.resolveSibling(file.getFileName() + "." + UUID.randomUUID() + ".tmp");
            Files.writeString(tmp, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(document));
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (Exception e) {
            cleanup(tmp);
            log.warn("技能启停配置没能落盘 {}（{}），仅本次运行生效。", file, e.getMessage());
            return false;
        }
    }

    /**
     * 读侧校验，任一不满足即抛 {@link IllegalArgumentException}（整文件非法，不做局部补救——
     * 半份配置比没有配置更难解释）：根必须是对象；{@code version} 必须是 1；{@code disabled} 缺省视为空，
     * 存在则必须是字符串数组。未知顶层键忽略（向前兼容）。
     */
    private static Set<String> parse(String json) {
        JsonNode root = MAPPER.readTree(json);
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("根节点必须是对象");
        }
        JsonNode version = root.get("version");
        if (version == null || !version.isInt() || version.intValue() != VERSION) {
            throw new IllegalArgumentException("不支持的 version");
        }
        JsonNode names = root.get("disabled");
        if (names == null) {
            return Set.of();
        }
        if (!names.isArray()) {
            throw new IllegalArgumentException("disabled 必须是字符串数组");
        }
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (JsonNode n : names) {
            if (!n.isString()) {
                throw new IllegalArgumentException("disabled 元素必须是字符串");
            }
            out.add(n.stringValue());
        }
        return out;
    }

    private static void cleanup(Path tmp) {
        if (tmp == null) {
            return;
        }
        try {
            Files.deleteIfExists(tmp);
        } catch (Exception ignored) {
        }
    }
}
