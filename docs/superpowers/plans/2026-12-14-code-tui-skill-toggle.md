# code-tui 技能启用 / 禁用 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让用户在 code-tui 里随时禁用 / 启用某个技能——禁用后模型看不到、调不到、`/skill` 挂不上，状态落
`<root>/.codetui/skills.json` 跨进程记住；顺带修掉「同名技能工具路由到用户级」的 bug。

**Architecture:** `SkillCatalog` 六层扫描去重得到胜者 → 按 `SkillEnablementStore` 的禁用集过滤 → `SkillToolFactory`
用库公开的 `SkillsFunction` 直接构建 `Skill` 工具 → `ReloadableSkillTool` 原子换快照。UI 侧 `/skills` 变成
`/mcp` 式管理面板，`/skill` 只列启用项。

**Tech Stack:** Java 17、Spring AI 2.1.0、spring-ai-agent-utils 0.14.0、Jackson 3（`tools.jackson.*`）、JUnit 5、
logback `ListAppender`、TamboUI Inline。

**Spec:** [docs/superpowers/specs/2026-12-14-code-tui-skill-toggle-design.md](../specs/2026-12-14-code-tui-skill-toggle-design.md)

## Global Constraints

- 语言级别锁 17（`maven.compiler.release=17`），不用更高版本语法 / API。
- 测试命令**必须**带模块作用域与 `-am`；单类命令**必须**带 `-Dsurefire.failIfNoSpecifiedTests=false`（根 pom 的空 demo
  模块会打挂整仓 `mvn test`）：
  - 多个类：`mvn -pl springai-code-tui -am test -Dtest='A,B' -Dsurefire.failIfNoSpecifiedTests=false`
  - 全量：`mvn -pl springai-code-tui -am test`
- 先写测试并**真的看到它红**，再做最小实现；断言要能被反向改动杀死（断言自定义文案并断言不含默认片段）。
- 预期 WARN 的用例用 logback `ListAppender` 接管 logger 并显式断言（照 `ThinkingConfigStoreTest`），不许裸静音。
- 注释、日志、错误消息、提交正文一律中文；提交信息 `type: 说明` 前缀；一次提交只做一件事，功能与其测试同一提交。
- 不直接提交 main：所有提交落在 `feature/skill-toggle`，最后 `--no-ff` 合并；**不推送**。
- 下文给出的用户 / 模型可见文案是规格的一部分，**逐字使用**。
- 下文路径省略前缀 `springai-code-tui/src/main/java/io/github/javaside/springai/codetui/`（主代码）与
  `springai-code-tui/src/test/java/io/github/javaside/springai/codetui/`（测试）；命令在仓库根目录执行。

## Review Focus

1. 手改 `skills.json` 写成 `"disabled": null` → 整文件非法、WARN、按全部启用处理，**原文件不动**
   （Task 2 `nullDisabledArrayIsRejected`、`malformedFileIsLeftUntouched`）。
2. 技能名含 JSON 需转义的字符（引号、反斜杠）→ 落盘往返不坏（Task 2 `roundTripKeepsNamesNeedingEscapes`）。
3. `skills.json` 里有已不在磁盘上的陈旧禁用名 → 不影响装载、不报错；切别的技能时**保留**它
   （Task 2 `setDisabledKeepsUnrelatedEntries`、Task 3 `staleDisabledName_isHarmless`）。
4. 面板打开后清单在按键之间变短（高亮下标越界）→ 夹下标，绝不 `IndexOutOfBoundsException`
   （Task 5 `indexClampedWhenCatalogShrinks`）。
5. 挂载后禁用、发送前又启用 → 技能照常注入（守卫必须读实时状态，不能缓存）
   （Task 5 `mountedThenReEnabled_sendsWithSkill`）。

---

### Task 1: `SkillToolFactory` —— 从去重后的 Skill 表直接构建 Skill 工具（修同名路由）

**Files:**
- Create: `agent/skill/SkillToolFactory.java`
- Modify: `agent/skill/SkillCatalog.java:98-118`（`load`）、`:144-163`（`collect`）
- Test: `agent/skill/SkillToolFactoryTest.java`（新）、`agent/skill/SkillCatalogTest.java:59-73`

**Interfaces:**
- Produces: `final class SkillToolFactory`（包级）；`static ToolCallback build(Collection<SkillsTool.Skill> winners)`
  ——winners 已按 name 去重、按优先级序、**至少一个**（空集合抛 `IllegalArgumentException("至少需要一个技能才能构建 Skill 工具")`）；
  返回名恒为 `Skill` 的 `FunctionToolCallback`。`static String toolDescriptionTemplate()`（包级，仅供守卫测试）。
- `SkillCatalog.Loaded(skills, tool, descriptionFixes)` 三字段与语义不变。

- [ ] **Step 0: 开分支并先落设计稿与计划**

Run: `git status --porcelain`（除两个新文档外必须为空）→ `git checkout -b feature/skill-toggle` →

```bash
git add docs/superpowers/specs/2026-12-14-code-tui-skill-toggle-design.md docs/superpowers/plans/2026-12-14-code-tui-skill-toggle.md
git commit -m "docs: 技能启用/禁用——设计稿与实施计划"
```

- [ ] **Step 1: 写失败测试（SkillCatalogTest）**

在 `sameName_projectOverridesUser` 末尾追加：

```java
        // 工具侧必须与清单同一个胜者：库 uniqueByName 是「先注册者胜」，整层目录按用户层在前喂给 Builder 时，
        // 描述与调用都路由到用户级——与「项目 > 用户」相反。
        String desc = loaded.tool().getToolDefinition().description();
        assertTrue(desc.contains("<description>项目自定义规范。</description>"), "工具描述应是项目级那份");
        assertFalse(desc.contains("用户级默认规范"), "工具描述不应残留用户级那份");
        String body = decode(loaded.tool().call("{\"command\":\"git-commit-message\"}"));
        assertTrue(body.contains(root.resolve(SkillCatalog.DIR_NAME).resolve("git-commit-message").toString()),
                "调用应路由到项目级技能目录");
        assertFalse(body.contains(homeDir.resolve(SkillCatalog.DIR_NAME).toString()), "不应路由到用户级目录");
```

类内加辅助方法（`ToolCallback.call` 对返回 String 的工具返回 JSON 字符串字面量，解回原文再断言）：

```java
    private static String decode(String toolResult) {
        return tools.jackson.databind.json.JsonMapper.builder().build().readValue(toolResult, String.class);
    }
```

补 `import static org.junit.jupiter.api.Assertions.assertFalse;`。

- [ ] **Step 2: 跑测试确认红**

Run: `mvn -pl springai-code-tui -am test -Dtest='SkillCatalogTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: FAIL，`sameName_projectOverridesUser` 报「工具描述应是项目级那份」（旧实现描述里是 `用户级默认规范。`）。

- [ ] **Step 3: 写失败测试（SkillToolFactoryTest，新文件；此时因类不存在而编译失败 = 红）**

```java
package io.github.javaside.springai.codetui.agent.skill;

/** SkillToolFactory：绕过库 Builder 直接构建 Skill 工具——模板副本守卫 + 与 Builder 的等价性。 */
class SkillToolFactoryTest {

    /** 模板副本守卫：库改了 TOOL_DESCRIPTION_TEMPLATE（或改了字段名）这里必须红，升级时据此复核副本。 */
    @Test
    void templateMatchesUpstream() throws Exception {
        Field field = SkillsTool.class.getDeclaredField("TOOL_DESCRIPTION_TEMPLATE");
        field.setAccessible(true);
        assertEquals(field.get(null), SkillToolFactory.toolDescriptionTemplate(),
                "描述模板必须是库 0.14.0 TOOL_DESCRIPTION_TEMPLATE 的逐字副本");
    }

    /** 等价性：同一批技能下，工厂产物与库 Builder 产物逐字相等（name / inputSchema / description / call）。 */
    @Test
    void equivalentToLibraryBuilder(@TempDir Path layer) throws Exception {
        writeSkill(layer, "alpha", "甲技能。");
        writeSkill(layer, "beta", "乙技能。");
        List<SkillsTool.Skill> loaded = Skills.loadDirectory(layer.toString());

        ToolCallback ours = SkillToolFactory.build(loaded);
        ToolCallback theirs = SkillsTool.builder().addSkillsDirectory(layer.toString()).build();

        assertEquals(theirs.getToolDefinition().name(), ours.getToolDefinition().name());
        assertEquals(theirs.getToolDefinition().inputSchema(), ours.getToolDefinition().inputSchema());
        assertEquals(theirs.getToolDefinition().description(), ours.getToolDefinition().description(),
                "描述模板与 <available_skills> XML 都应与 Builder 逐字一致");
        assertEquals(theirs.call("{\"command\":\"beta\"}"), ours.call("{\"command\":\"beta\"}"),
                "call 返回应含同样的 Base directory 前缀与正文");
    }

    @Test
    void buildRejectsEmpty() {
        assertThrows(IllegalArgumentException.class, () -> SkillToolFactory.build(List.of()));
    }

    private static void writeSkill(Path layer, String name, String description) throws IOException {
        Path dir = layer.resolve(name);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("SKILL.md"), """
                ---
                name: %s
                description: %s
                ---

                # %s

                正文 %s。
                """.formatted(name, description, name, name));
    }
}
```

imports：`java.lang.reflect.Field`、`java.io.IOException`、`java.nio.file.*`、`java.util.List`、
`org.junit.jupiter.api.Test`、`org.junit.jupiter.api.io.TempDir`、`org.springaicommunity.agent.tools.SkillsTool`、
`org.springaicommunity.agent.utils.Skills`、`org.springframework.ai.tool.ToolCallback`、
`Assertions.assertEquals/assertThrows`。

- [ ] **Step 4: 实现 `SkillToolFactory`**

```java
final class SkillToolFactory {

    /** 库 SkillsTool.TOOL_DESCRIPTION_TEMPLATE（0.14.0）的逐字副本——该字段是 private，绕过 Builder 自建时只能抄。
     *  SkillToolFactoryTest.templateMatchesUpstream 反射比对原件，库升级改了模板会直接红。 */
    private static final String TOOL_DESCRIPTION_TEMPLATE = """
            Execute a skill within the main conversation

            <skills_instructions>
            When users ask you to perform tasks, check if any of the available skills below can help complete the task more effectively. Skills provide specialized capabilities and domain knowledge.

            How to use skills:
            - Invoke skills using this tool with the skill name only (no arguments)
            - When you invoke a skill, you will see <command-message>The "{name}" skill is loading</command-message>
            - The skill's prompt will expand and provide detailed instructions on how to complete the task

            NOTE: Response always starts start with the base directory of the skill execution environment. You can use this to retrieve additional files of call shell commands.
            Skill description follows after the base directory line.

            Important:
            - Only use skills listed in <available_skills> below
            - Do not invoke a skill that is already running
            </skills_instructions>

            <available_skills>
            %s
            </available_skills>
            """;

    private SkillToolFactory() {
    }

    /** 照库 Builder.build() 同构：XML 由库 Skill.toXml() 生成，模板填 <available_skills>，入参类型仍是 SkillsInput。 */
    static ToolCallback build(Collection<SkillsTool.Skill> winners) {
        if (winners.isEmpty()) {
            throw new IllegalArgumentException("至少需要一个技能才能构建 Skill 工具");
        }
        String xml = winners.stream().map(SkillsTool.Skill::toXml).collect(Collectors.joining("\n"));
        Map<String, SkillsTool.Skill> byName = new LinkedHashMap<>();
        winners.forEach(s -> byName.put(s.name(), s));
        return FunctionToolCallback.builder("Skill", new SkillsTool.SkillsFunction(Map.copyOf(byName)))
                .description(TOOL_DESCRIPTION_TEMPLATE.formatted(xml))
                .inputType(SkillsTool.SkillsInput.class)
                .build();
    }

    static String toolDescriptionTemplate() {
        return TOOL_DESCRIPTION_TEMPLATE;
    }
}
```

模板若对不齐，用下面命令对照原件（文本块逐行等量缩进即可，守卫测试会验证）：
`unzip -p ~/.m2/repository/org/springaicommunity/spring-ai-agent-utils/0.14.0/spring-ai-agent-utils-0.14.0-sources.jar org/springaicommunity/agent/tools/SkillsTool.java | sed -n '45,70p'`

- [ ] **Step 5: `SkillCatalog.load` 改从胜者表构建**

`load(Path projectRoot, Path homeDir)` 内：`byName` 改为 `LinkedHashMap<String, Winner>`，`Winner` 是私有 record
`Winner(SkillInfo info, SkillsTool.Skill skill)`；`collect(...)` 的 `out.put(sk.name(), new Winner(new SkillInfo(sk.name(), description, source), sk))`。
删掉 `contributed` 列表与 Builder 调用，改为：

```java
        List<Winner> winners = List.copyOf(byName.values());
        if (winners.isEmpty()) {
            return new Loaded(List.of(), null, Map.of());   // 无技能：不注册工具
        }
        List<SkillInfo> infos = winners.stream().map(Winner::info).toList();
        return new Loaded(infos, SkillToolFactory.build(winners.stream().map(Winner::skill).toList()), Map.copyOf(fixes));
```

类注释里「Builder 亦用 addSkillsDirectory」一段改为：工具由 `SkillToolFactory` 从**去重后的胜者**直接构建——
库 `uniqueByName` 是先注册者胜，整层目录按用户层在前喂 Builder 会让同名技能的工具描述与调用都落到用户级，与清单（后胜ち）矛盾。

- [ ] **Step 6: 跑测试确认绿**

Run: `mvn -pl springai-code-tui -am test -Dtest='SkillCatalogTest,SkillToolFactoryTest,ReloadableSkillToolTest,CodingAgentSkillReloadTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: PASS（全部）。

- [ ] **Step 7: 提交**

```bash
git add springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/skill/SkillToolFactory.java \
        springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/skill/SkillCatalog.java \
        springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/skill/SkillToolFactoryTest.java \
        springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/skill/SkillCatalogTest.java
git commit -m "fix: 同名技能路由到用户级——Skill 工具改从去重后的 Skill 表直接构建（SkillToolFactory）"
```

### Task 2: `SkillEnablementStore` —— 禁用集落盘 `<root>/.codetui/skills.json`

**Files:**
- Create: `agent/skill/SkillEnablementStore.java`
- Test: `agent/skill/SkillEnablementStoreTest.java`（新）

**Interfaces:**
- Produces（public，后续 Task 4 / 5 经 `ReloadableSkillTool` 间接使用）:

```java
public final class SkillEnablementStore {
    public static SkillEnablementStore inMemory();                       // 不落盘（测试 / root 为 null）
    public static SkillEnablementStore load(Path root);                  // root == null → inMemory
    public static Path fileFor(Path root);                               // root/.codetui/skills.json
    public synchronized Set<String> disabled();                          // 不可变、保持插入序
    public synchronized boolean setDisabled(String name, boolean disabled);   // true = 发生了变化；name 空白抛 IllegalArgumentException
    public synchronized boolean save();                                  // inMemory 恒 true；IO 失败 WARN + false，内存态保留
}
```

- 文件格式：`{"version":1,"disabled":["a","b"]}`，pretty-print（同 `ThinkingConfigStore`）。
- 读侧校验（任一不满足 → 抛 `IllegalArgumentException` → `load` 捕获、WARN
  「技能启停配置 {} 不是合法配置（{}），本次按全部启用处理。」、返回空集，**原文件不动**）：根必须是对象；
  `version` 必须是 int 且 == 1；`disabled` **缺省视为空**（静默）；存在则必须是数组且每个元素都是字符串
  （`null`、对象、数字都是非法）；重复键非法（`StreamReadFeature.STRICT_DUPLICATE_DETECTION`）。未知顶层键忽略（向前兼容）。
- 写侧：`Files.createDirectories(parent)` → tmp（`<file>.<UUID>.tmp`）→ `ATOMIC_MOVE`（不支持则降级）→ 失败清理 tmp。
  **不做** `copyPosixPermissions`（不是授权文件）。照 `ThinkingConfigStore.save()` 同构。

- [ ] **Step 1: 写失败测试（新文件；类不存在 → 编译失败 = 红）**

```java
package io.github.javaside.springai.codetui.agent.skill;

/** SkillEnablementStore：<root>/.codetui/skills.json 的读写语义（照 ThinkingConfigStoreTest 的 ListAppender 纪律）。 */
class SkillEnablementStoreTest {

    @Test
    void roundTrip(@TempDir Path root) {
        SkillEnablementStore store = SkillEnablementStore.load(root);
        assertTrue(store.setDisabled("hyperframes", true));
        assertTrue(store.setDisabled("brainstorming", true));
        assertTrue(store.save());

        assertEquals(List.of("hyperframes", "brainstorming"), List.copyOf(SkillEnablementStore.load(root).disabled()),
                "落盘再读回应保持插入序");
    }

    @Test
    void missingFileIsEmptyAndSilent(@TempDir Path root) {
        ListAppender<ILoggingEvent> appender = attach();
        try {
            assertTrue(SkillEnablementStore.load(root).disabled().isEmpty());
            assertTrue(appender.list.isEmpty(), "文件缺失是常态，不该有日志");
        } finally {
            detach(appender);
        }
    }

    @Test
    void missingDisabledKeyMeansEmptyAndSilent(@TempDir Path root) throws Exception {
        writeConfig(root, "{\"version\":1}");
        ListAppender<ILoggingEvent> appender = attach();
        try {
            assertTrue(SkillEnablementStore.load(root).disabled().isEmpty());
            assertTrue(appender.list.isEmpty(), "disabled 缺省视为空，不是错误");
        } finally {
            detach(appender);
        }
    }

    @Test
    void unknownTopLevelKeysAreIgnored(@TempDir Path root) throws Exception {
        writeConfig(root, "{\"version\":1,\"disabled\":[\"a\"],\"future\":1}");
        assertEquals(Set.of("a"), SkillEnablementStore.load(root).disabled());
    }

    @Test
    void wrongVersionIsRejected(@TempDir Path root) throws Exception {
        assertRejected(root, "{\"version\":2,\"disabled\":[]}");
    }

    @Test
    void nullDisabledArrayIsRejected(@TempDir Path root) throws Exception {
        assertRejected(root, "{\"version\":1,\"disabled\":null}");
    }

    @Test
    void nonStringEntryIsRejected(@TempDir Path root) throws Exception {
        assertRejected(root, "{\"version\":1,\"disabled\":[\"a\",1]}");
    }

    @Test
    void duplicateKeyIsRejected(@TempDir Path root) throws Exception {
        assertRejected(root, "{\"version\":1,\"disabled\":[],\"disabled\":[\"a\"]}");
    }

    @Test
    void rootNotObjectIsRejected(@TempDir Path root) throws Exception {
        assertRejected(root, "[]");
    }

    @Test
    void malformedFileIsLeftUntouched(@TempDir Path root) throws Exception {
        Path file = writeConfig(root, "{");
        assertRejected(root, "{");
        assertEquals("{", Files.readString(file), "读侧判定非法后原文件必须一字不动");
        assertTrue(Files.isRegularFile(file), "坏文件不得被删除或替换");
    }

    @Test
    void roundTripKeepsNamesNeedingEscapes(@TempDir Path root) {
        SkillEnablementStore store = SkillEnablementStore.load(root);
        for (String name : List.of("c++", "a\"b", "back\\slash", "中文 名")) {
            store.setDisabled(name, true);
        }
        assertTrue(store.save());

        assertEquals(Set.of("c++", "a\"b", "back\\slash", "中文 名"), SkillEnablementStore.load(root).disabled(),
                "含引号 / 反斜杠 / 空白的技能名应经 JSON 转义往返不坏");
    }

    @Test
    void sameStateReturnsFalse(@TempDir Path root) {
        SkillEnablementStore store = SkillEnablementStore.load(root);
        assertTrue(store.setDisabled("a", true));
        assertFalse(store.setDisabled("a", true), "已是禁用态不应报告变化");
        assertTrue(store.setDisabled("a", false));
        assertFalse(store.setDisabled("a", false), "已是启用态不应报告变化");
    }

    @Test
    void setDisabledKeepsUnrelatedEntries(@TempDir Path root) {
        SkillEnablementStore store = SkillEnablementStore.load(root);
        store.setDisabled("ghost-never-on-disk", true);   // 陈旧条目：目录早已不在
        store.setDisabled("a", true);
        store.setDisabled("a", false);
        assertEquals(Set.of("ghost-never-on-disk"), store.disabled(), "启用一个技能不得顺手清掉别的禁用项");
    }

    @Test
    void blankNameIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> SkillEnablementStore.inMemory().setDisabled(" ", true));
    }

    @Test
    void saveCreatesParentDirectoriesAndWritesVersionedJson(@TempDir Path root) throws Exception {
        SkillEnablementStore store = SkillEnablementStore.load(root);
        store.setDisabled("a", true);
        assertTrue(store.save());

        JsonNode doc = JsonMapper.builder().build().readTree(Files.readString(SkillEnablementStore.fileFor(root)));
        assertEquals(1, doc.get("version").intValue());
        assertEquals(1, doc.get("disabled").size());
        assertEquals("a", doc.get("disabled").get(0).stringValue());
    }

    @Test
    void saveFailureReturnsFalseAndKeepsMemoryState(@TempDir Path root) throws Exception {
        Path file = SkillEnablementStore.fileFor(root);
        Files.createDirectories(file);                       // 把目标路径占成非空目录 → 写入必然失败
        Files.writeString(file.resolve("occupant"), "x");
        ListAppender<ILoggingEvent> appender = attach();
        SkillEnablementStore store = SkillEnablementStore.load(root);
        try {
            store.setDisabled("a", true);
            assertFalse(store.save(), "落盘失败必须如实返回 false");
            assertEquals(Set.of("a"), store.disabled(), "落盘失败时内存态仍生效（仅本次运行）");
            assertTrue(appender.list.stream().anyMatch(e -> e.getFormattedMessage().contains("没能落盘")));
        } finally {
            detach(appender);
        }
    }

    @Test
    void nullRootGivesInMemoryStore() {
        SkillEnablementStore store = SkillEnablementStore.load(null);
        store.setDisabled("x", true);
        assertTrue(store.save());
        assertEquals(Set.of("x"), store.disabled());
    }

    /** 写入一份配置，断言 load 判非法：空集 + 恰好一条 WARN。 */
    private static void assertRejected(Path root, String json) throws Exception {
        writeConfig(root, json);
        ListAppender<ILoggingEvent> appender = attach();
        try {
            assertTrue(SkillEnablementStore.load(root).disabled().isEmpty(), "非法配置应按全部启用处理");
            assertEquals(1, appender.list.size(), "应恰好一条 WARN");
            assertTrue(appender.list.get(0).getFormattedMessage().contains("不是合法配置"),
                    "WARN 文案应说明「不是合法配置」，实际：" + appender.list.get(0).getFormattedMessage());
        } finally {
            detach(appender);
        }
    }

    private static Path writeConfig(Path root, String json) throws Exception {
        Path file = SkillEnablementStore.fileFor(root);
        Files.createDirectories(file.getParent());
        Files.writeString(file, json);
        return file;
    }

    private static ListAppender<ILoggingEvent> attach() {
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        ((Logger) LoggerFactory.getLogger(SkillEnablementStore.class)).addAppender(appender);
        return appender;
    }

    private static void detach(ListAppender<ILoggingEvent> appender) {
        ((Logger) LoggerFactory.getLogger(SkillEnablementStore.class)).detachAppender(appender);
    }
}
```

imports：`ch.qos.logback.classic.Logger`、`ch.qos.logback.classic.spi.ILoggingEvent`、`ch.qos.logback.core.read.ListAppender`、
`org.junit.jupiter.api.Test`、`org.junit.jupiter.api.io.TempDir`、`org.slf4j.LoggerFactory`、`tools.jackson.databind.JsonNode`、
`tools.jackson.databind.json.JsonMapper`、`java.nio.file.Files/Path`、`java.util.List/Set`、`Assertions.*`。

- [ ] **Step 2: 跑测试确认红**

Run: `mvn -pl springai-code-tui -am test -Dtest='SkillEnablementStoreTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: COMPILATION ERROR（`SkillEnablementStore` 不存在）。

- [ ] **Step 3: 实现 `SkillEnablementStore`**

按上面 Interfaces 的签名与规则实现，结构照 `ThinkingConfigStore`（private 构造 + 静态工厂；`load` 的 `catch (Exception e)`；
`save` 的 tmp/原子移动/cleanup）。内部状态用 `LinkedHashSet<String>`，`disabled()` 返回
`Collections.unmodifiableSet(new LinkedHashSet<>(disabled))`（`Set.copyOf` 不保序，roundTrip 用例会红）。
`parse` 用 Jackson 3：`readTree` → `isObject/isInt/intValue/isArray/isString/stringValue`，数组用 `for (JsonNode n : arr)` 遍历。

- [ ] **Step 4: 跑测试确认绿**

Run: 同 Step 2。Expected: PASS（全部用例）。

- [ ] **Step 5: 提交**

```bash
git add springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/skill/SkillEnablementStore.java \
        springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/skill/SkillEnablementStoreTest.java
git commit -m "feat: 技能启停状态落盘——SkillEnablementStore（<root>/.codetui/skills.json）"
```

---

### Task 3: `SkillCatalog` 按禁用集过滤 + `SkillInfo.enabled`

**Files:**
- Modify: `agent/skill/SkillInfo.java`、`agent/skill/SkillCatalog.java:81-118`（`load` 两个重载）、`:120-134`（`layers`）、
  `:174-177`（`homeDir`）、`agent/skill/ReloadableSkillTool.java:49-67`（构造改走新重载，仅求编译通过）
- Test: `agent/skill/SkillCatalogTest.java`

**Interfaces:**
- Consumes: Task 1 的 `SkillToolFactory.build(Collection<Skill>)`。
- Produces:
  - `public record SkillInfo(String name, String description, String source, boolean enabled)`，外加 3 参构造
    `public SkillInfo(String name, String description, String source)` 委托到 4 参且 `enabled=true`（现有 4 处测试调用不动）。
  - `static Loaded load(Path projectRoot, Path homeDir, Set<String> disabled)`（包级，唯一实现）；
    `static Loaded load(Path projectRoot, Path homeDir)` 保留 = `load(projectRoot, homeDir, Set.of())`；
    `static Path homeDir()` 改包级可见；**删除** `load(Path projectRoot)`。
  - `Loaded.skills` 含**全部**技能（禁用项 `enabled=false`）；`Loaded.tool` 只含启用项；全部禁用或无技能 → `tool == null`。

- [ ] **Step 1: 写失败测试（SkillCatalogTest 追加）**

```java
    /** 未传禁用集 / 禁用集为空：清单里每个技能都是启用态。 */
    @Test
    void enabledDefaultsTrue_whenNothingDisabled(@TempDir Path root, @TempDir Path homeDir) throws Exception {
        writeSkill(root, "api-review", "审查 REST API 设计。");

        assertTrue(find(SkillCatalog.load(root, homeDir).skills(), "api-review").enabled());
        assertTrue(find(SkillCatalog.load(root, homeDir, Set.of()).skills(), "api-review").enabled());
    }

    /** 禁用项：清单仍列出（enabled=false，供 /skills 面板再启用），但不进 Skill 工具描述。 */
    @Test
    void disabledSkill_excludedFromToolButListed(@TempDir Path root, @TempDir Path homeDir) throws Exception {
        writeSkill(root, "api-review", "审查 REST API 设计。");
        writeSkill(root, "seam-craft", "接缝工艺。");

        SkillCatalog.Loaded loaded = SkillCatalog.load(root, homeDir, Set.of("api-review"));

        SkillInfo api = find(loaded.skills(), "api-review");
        assertFalse(api.enabled(), "禁用项应仍在清单里且 enabled=false");
        assertTrue(find(loaded.skills(), "seam-craft").enabled());
        assertNotNull(loaded.tool(), "仍有启用项时工具必须存在");
        String desc = loaded.tool().getToolDefinition().description();
        assertFalse(desc.contains("<name>api-review</name>"), "禁用项不得出现在 <available_skills>");
        assertTrue(desc.contains("<name>seam-craft</name>"), "启用项不受影响");
    }

    /** 全部禁用：工具为 null（代理退化为空 Skill 工具），清单仍完整列出。 */
    @Test
    void allDisabled_returnsNullTool(@TempDir Path root, @TempDir Path homeDir) throws Exception {
        writeSkill(root, "api-review", "审查 REST API 设计。");

        SkillCatalog.Loaded loaded = SkillCatalog.load(root, homeDir, Set.of("api-review"));

        assertNull(loaded.tool(), "全部禁用时不应构建工具");
        assertEquals(1, loaded.skills().size(), "清单仍应列出被禁用的技能");
        assertFalse(loaded.skills().get(0).enabled());
    }

    /** 禁用集里的陈旧名字（技能目录早已不在）：无害，不影响其它技能的启用态。 */
    @Test
    void staleDisabledName_isHarmless(@TempDir Path root, @TempDir Path homeDir) throws Exception {
        writeSkill(root, "api-review", "审查 REST API 设计。");

        SkillCatalog.Loaded loaded = SkillCatalog.load(root, homeDir, Set.of("ghost-never-on-disk"));

        assertTrue(find(loaded.skills(), "api-review").enabled());
        assertNotNull(loaded.tool());
    }

    /**
     * 嵌套布局：技能目录下还有子目录 SKILL.md（库 loadDirectory 递归会把两者都扫成独立技能）。
     * 禁用子技能、父技能启用时，子技能不得随父目录漏回工具——这正是不走 Builder 按目录重读的理由（spec §3.2/§5.1）。
     */
    @Test
    void nestedSkillDisabled_doesNotLeakThroughParent(@TempDir Path root, @TempDir Path homeDir) throws Exception {
        writeRawSkill(root, "parent", """
                ---
                name: parent
                description: 父技能。
                ---

                父正文。
                """);
        Path nested = root.resolve(SkillCatalog.DIR_NAME).resolve("parent").resolve("refs");
        Files.createDirectories(nested);
        Files.writeString(nested.resolve("SKILL.md"), """
                ---
                name: nested
                description: 嵌套子技能。
                ---

                嵌套正文。
                """);

        SkillCatalog.Loaded loaded = SkillCatalog.load(root, homeDir, Set.of("nested"));

        assertFalse(find(loaded.skills(), "nested").enabled(), "嵌套子技能应在清单里且 enabled=false");
        assertTrue(find(loaded.skills(), "parent").enabled());
        String desc = loaded.tool().getToolDefinition().description();
        assertFalse(desc.contains("<name>nested</name>"), "被禁用的嵌套子技能不得随父目录漏进工具");
        assertTrue(desc.contains("<name>parent</name>"));
        String body = decode(loaded.tool().call("{\"command\":\"nested\"}"));
        assertFalse(body.contains("嵌套正文"), "被禁用的嵌套子技能不得可调用");
    }
```

补 `import java.util.Set;`。

- [ ] **Step 2: 跑测试确认红**

Run: `mvn -pl springai-code-tui -am test -Dtest='SkillCatalogTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: COMPILATION ERROR（`SkillInfo` 无 `enabled()`、`load` 无 3 参重载）。

- [ ] **Step 3: 实现 `SkillInfo.enabled` + `SkillCatalog` 过滤**

- `SkillInfo`：record 加第 4 个组件 `boolean enabled`，javadoc 补一句「`/skills` 面板据此画 ✓/○；禁用项不进
  `Skill` 工具描述、不可调用」；加 3 参构造委托（注释：旧调用方与测试桩默认启用）。
- `SkillCatalog`：`load(projectRoot, homeDir)` 委托到 `load(projectRoot, homeDir, Set.of())`；3 参版里 `collect` 构造
  `new SkillInfo(sk.name(), description, source, !disabled.contains(sk.name()))`；构建工具只喂启用的胜者：

```java
        List<Winner> winners = List.copyOf(byName.values());
        if (winners.isEmpty()) {
            return new Loaded(List.of(), null, Map.of());   // 无技能：不注册工具
        }
        List<SkillInfo> infos = winners.stream().map(Winner::info).toList();
        List<SkillsTool.Skill> enabled = winners.stream().map(Winner::skill)
                .filter(s -> !disabled.contains(s.name())).toList();
        // 全部禁用也返回 null 工具：ReloadableSkillTool 据此退化为空 Skill 工具（始终注册，/skills 仍可再启用）
        return new Loaded(infos, enabled.isEmpty() ? null : SkillToolFactory.build(enabled), Map.copyOf(fixes));
```

  删除 1 参 `load(Path)`；`homeDir()` 改包级可见。
- `ReloadableSkillTool` 构造（本任务只求编译通过，Task 4 再接入 store）：
  生产构造的 Supplier 改为 `() -> SkillCatalog.load(projectRoot, SkillCatalog.homeDir())`；`forTest` 的改为
  `() -> SkillCatalog.load(projectRoot, homeDir)`（都走 2 参「全部启用」重载）。

- [ ] **Step 4: 跑测试确认绿**

Run: `mvn -pl springai-code-tui -am test -Dtest='SkillCatalogTest,SkillToolFactoryTest,ReloadableSkillToolTest,CodingAgentSkillReloadTest,CodeTuiViewBindingsTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: PASS。

- [ ] **Step 5: 提交**

```bash
git add springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/skill/SkillInfo.java \
        springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/skill/SkillCatalog.java \
        springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/skill/ReloadableSkillTool.java \
        springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/skill/SkillCatalogTest.java
git commit -m "feat: SkillCatalog 按禁用集过滤——禁用项不进 Skill 工具、清单标 enabled=false"
```

### Task 4: `ReloadableSkillTool` 运行期启停 + `SkillToggleResult` + `CodingAgent` / `SubmitHandler` 门面

**Files:**
- Create: `agent/skill/SkillToggleResult.java`
- Modify: `agent/skill/ReloadableSkillTool.java`（全文重构构造 / 快照 / call）、`agent/CodingAgent.java:878-893`（`injectSkill`）、
  `:993-994`（`skills()` 旁加 `setSkillEnabled`）、`agent/seam/SubmitHandler.java:106-110`
- Test: `agent/skill/ReloadableSkillToolTest.java`（追加）、`agent/CodingAgentSkillInjectTest.java`（追加）、
  `agent/CodingAgentSkillReloadTest.java`（追加）

**Interfaces:**
- Consumes: Task 2 `SkillEnablementStore`（`inMemory/load/setDisabled/disabled/save`）、Task 3 `SkillCatalog.load(root, home, disabled)`、
  `SkillInfo.enabled()`。
- Produces:
  - `public record SkillToggleResult(boolean applied, boolean persisted)`（`agent.skill`；跨 seam 同 `McpRegistry.ToggleResult` 先例）。
  - `ReloadableSkillTool`：`public SkillToggleResult setDisabled(String name, boolean disabled)`；`public boolean isDisabled(String name)`；
    包级 `static ReloadableSkillTool forTest(Path projectRoot, Path homeDir, SkillEnablementStore store)`；构造器
    `ReloadableSkillTool(Path projectRoot)` 内部 `SkillEnablementStore.load(projectRoot)`。
  - `SubmitHandler` / `CodingAgent`：`SkillToggleResult setSkillEnabled(String name, boolean enabled)`
    （default 返回 `new SkillToggleResult(false, false)`；agent 侧委托 `reloadableSkill.setDisabled(name, !enabled)`）。
- 文案（逐字）：
  - 拦截：`"技能 " + name + " 已被用户禁用（/skills 面板可启用），不要重试，按无此技能处理。"`
  - 全部禁用的空 delegate 调用：`"当前技能已全部被禁用，无可用技能。可在 /skills 面板重新启用。"`
  - 无技能的空 delegate 调用：维持现有文案不动。

- [ ] **Step 1: 写失败测试（ReloadableSkillToolTest 追加；编译失败 = 红）**

```java
    /** 禁用：清单仍列出（enabled=false）、描述摘除、调用返回指路提示；其它技能不受影响。 */
    @Test
    void disabledSkill_leavesDescriptionAndCallReturnsHint(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeSkill(root, "api-review", "审查 REST API 设计。");
        writeSkill(root, "seam-craft", "接缝工艺。");
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir);

        SkillToggleResult r = tool.setDisabled("api-review", true);

        assertTrue(r.applied()); assertTrue(r.persisted());
        assertFalse(tool.skills().stream().filter(s -> s.name().equals("api-review")).findFirst().orElseThrow().enabled(),
                "禁用项应仍在清单里且 enabled=false");
        assertTrue(tool.isDisabled("api-review"));
        assertFalse(tool.getToolDefinition().description().contains("<name>api-review</name>"), "描述应摘除禁用项");
        assertTrue(tool.getToolDefinition().description().contains("<name>seam-craft</name>"), "其它技能不受影响");
        String body = tool.call("{\"command\":\"api-review\"}");
        assertTrue(body.contains("技能 api-review 已被用户禁用"), "调用禁用项应返回指路提示，实际：" + body);
        assertTrue(body.contains("不要重试"), "提示应明确让模型不要重试");
        assertTrue(tool.call("{\"command\":\"seam-craft\"}").contains("测试技能正文"), "启用项应仍可调用");
    }

    /** 再启用：描述与调用都恢复。 */
    @Test
    void reEnable_restores(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeSkill(root, "api-review", "审查 REST API 设计。");
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir);
        tool.setDisabled("api-review", true);

        SkillToggleResult r = tool.setDisabled("api-review", false);

        assertTrue(r.applied()); assertTrue(r.persisted());
        assertFalse(tool.isDisabled("api-review"));
        assertTrue(tool.getToolDefinition().description().contains("<name>api-review</name>"));
        assertTrue(tool.call("{\"command\":\"api-review\"}").contains("测试技能正文"));
    }

    /** 切到已是的状态：算已应用、无需落盘（不是失败）。 */
    @Test
    void toggleToSameState_isAppliedAndPersisted(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeSkill(root, "api-review", "审查 REST API 设计。");
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir);
        tool.setDisabled("api-review", true);

        SkillToggleResult r = tool.setDisabled("api-review", true);

        assertTrue(r.applied()); assertTrue(r.persisted());
    }

    /** 全部禁用：代理仍在、名恒为 Skill，描述为空清单，调用提示「已全部禁用」而非「目录为空」。 */
    @Test
    void allDisabled_toolRemainsWithDisabledHint(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeSkill(root, "api-review", "审查 REST API 设计。");
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir);

        tool.setDisabled("api-review", true);

        assertEquals("Skill", tool.getToolDefinition().name(), "代理始终注册");
        assertTrue(tool.getToolDefinition().description().contains("(当前无可用技能)"));
        String body = tool.call("{\"command\":\"api-review\"}");
        assertTrue(body.contains("已全部被禁用"), "应区分「全部禁用」与「目录为空」，实际：" + body);
        assertFalse(body.contains("技能目录为空"), "不应把全部禁用说成目录为空");
    }

    /** 不在清单里的名字：不应用、store 不动、不落盘。 */
    @Test
    void unknownName_notApplied(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeSkill(root, "api-review", "审查 REST API 设计。");
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir, SkillEnablementStore.load(root));

        SkillToggleResult r = tool.setDisabled("ghost", true);

        assertFalse(r.applied()); assertFalse(r.persisted());
        assertTrue(Files.notExists(SkillEnablementStore.fileFor(root)), "未变更就不该写文件");
    }

    /** /reload 重扫后禁用集保持（禁用状态与目录内容是两回事）。 */
    @Test
    void reloadKeepsDisabledSet(@TempDir Path root, @TempDir Path homeDir) throws IOException {
        writeSkill(root, "api-review", "审查 REST API 设计。");
        ReloadableSkillTool tool = ReloadableSkillTool.forTest(root, homeDir);
        tool.setDisabled("api-review", true);

        writeSkill(root, "seam-craft", "接缝工艺。");
        tool.reload();

        assertTrue(tool.isDisabled("api-review"), "reload 不该复活已禁用的技能");
        assertTrue(tool.getToolDefinition().description().contains("<name>seam-craft</name>"), "新增技能照常可见");
    }

    /** 生产构造 + 真实 store：禁用落盘，新实例（模拟重启）读到同一状态。（真实 ~ 下的技能可能混入，断言只看项目级那个。） */
    @Test
    void productionConstructor_persistsAcrossInstances(@TempDir Path root) throws IOException {
        writeSkill(root, "persist-me", "验证落盘。");
        ReloadableSkillTool first = new ReloadableSkillTool(root);
        assertTrue(first.setDisabled("persist-me", true).persisted());
        assertTrue(Files.isRegularFile(SkillEnablementStore.fileFor(root)), "应写入 <root>/.codetui/skills.json");

        ReloadableSkillTool second = new ReloadableSkillTool(root);

        assertFalse(second.skills().stream().filter(s -> s.name().equals("persist-me")).findFirst().orElseThrow().enabled(),
                "新实例应从 skills.json 读到禁用态");
    }
```

- [ ] **Step 2: 写失败测试（CodingAgent 侧追加）**

`CodingAgentSkillInjectTest` 追加（imports 补 `java.nio.file.Files/Path`、`@TempDir`、`java.util.Map`、`ReloadableSkillTool`、`SkillCatalog`）：

```java
    /** 挂载的技能在发送前被禁用：不注入、不调工具（否则「Skill not found」会被包进 <skill_instruction>）。 */
    @Test
    void disabledSkill_isNotInjectedAndToolNotCalled(@TempDir Path root, @TempDir Path userDir) throws Exception {
        Path dir = root.resolve(SkillCatalog.DIR_NAME).resolve("api-review");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("SKILL.md"), "---\nname: api-review\ndescription: 审查。\n---\n正文。");
        ReloadableSkillTool reloadable = ReloadableSkillTool.forTest(root, userDir);
        reloadable.setDisabled("api-review", true);
        RecordingListener listener = new RecordingListener();
        ToolCallback decorated = new ToolEventCallback(reloadable, listener);
        CodingAgent agent = new CodingAgent(null, Map.of(), listener, "s", new AtomicLong(),
                null, null, null, List.of(), decorated, null, reloadable);

        agent.submit("消息", "api-review");

        assertTrue(listener.toolStarts.isEmpty(), "已禁用的技能不应调用 Skill 工具");
    }
```

`CodingAgentSkillReloadTest` 追加：

```java
    /** 启停门面委托可重载源：禁用后 skills() 即反映 enabled=false，再启用恢复。 */
    @Test
    void setSkillEnabled_delegatesToReloadable(@TempDir Path root, @TempDir Path userDir) throws IOException {
        writeSkill(root, "api-review", "审查 REST API 设计。");
        ReloadableSkillTool reloadable = ReloadableSkillTool.forTest(root, userDir);
        CodingAgent agent = new CodingAgent(null, Map.of(), new StubListener(), "s", new AtomicLong(),
                null, null, null, List.of(), null, null, reloadable);

        assertTrue(agent.setSkillEnabled("api-review", false).applied());
        assertFalse(agent.skills().stream().filter(s -> s.name().equals("api-review")).findFirst().orElseThrow().enabled());

        assertTrue(agent.setSkillEnabled("api-review", true).applied());
        assertTrue(agent.skills().stream().filter(s -> s.name().equals("api-review")).findFirst().orElseThrow().enabled());
    }

    /** 无可重载源（桩路径）：setSkillEnabled 如实返回未应用。 */
    @Test
    void setSkillEnabled_withoutReloadableSource_isNotApplied() {
        CodingAgent agent = new CodingAgent(null, new StubListener(), "s", new AtomicLong(),
                null, null, null, List.of(new SkillInfo("fixed", "固定技能", "项目")));

        SkillToggleResult r = agent.setSkillEnabled("fixed", false);

        assertFalse(r.applied()); assertFalse(r.persisted());
        assertTrue(agent.skills().get(0).enabled(), "桩路径清单不得被改写");
    }
```

- [ ] **Step 3: 跑测试确认红**

Run: `mvn -pl springai-code-tui -am test -Dtest='ReloadableSkillToolTest,CodingAgentSkillInjectTest,CodingAgentSkillReloadTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: COMPILATION ERROR（`SkillToggleResult` / `setDisabled` / `isDisabled` / `setSkillEnabled` 不存在）。

- [ ] **Step 4: 实现**

- `SkillToggleResult`：`public record SkillToggleResult(boolean applied, boolean persisted) {}`，javadoc 写清两字段语义
  （applied = 清单里有它且已切换；persisted = 已落盘或本无需落盘，false 表示「仅本次运行生效」）。
- `ReloadableSkillTool`：
  - `Snapshot` 增 `Set<String> disabled`（从 infos 派生，只含当前清单内的禁用名）。
  - 构造按 Interfaces；`loader = () -> SkillCatalog.load(projectRoot, home, store.disabled())`，`home` 取 `homeDir != null ? homeDir : SkillCatalog.homeDir()`。
  - `reload()`：`delegate = loaded.tool() != null ? loaded.tool() : emptyDelegate(loaded.skills().isEmpty() ? 无技能文案 : 全部禁用文案)`。
  - `setDisabled`：名字不在 `snapshot.infos()` → `(false, false)`；否则 `changed = enablement.setDisabled(...)`，`changed` 则 `reload()`，
    返回 `new SkillToggleResult(true, !changed || enablement.save())`。
  - `isDisabled`：`snapshot.disabled().contains(name)`。
  - `call` 两个重载都先过 `intercept`：Jackson 解析入参取 `command`（`MAPPER.readTree(input).get("command")`，`isString()` 才取
    `stringValue()`；任何 `RuntimeException` 视为解析失败 → 转发 delegate）；命中禁用名返回拦截文案。
    类内加 `private static final ObjectMapper MAPPER = JsonMapper.builder().build();`。
  - 类注释补一段「启停」：禁用项在装载期就被排除出 delegate（模型侧零残留）；拦截只为「回合中途禁用 / 恢复的旧会话里模型凭记忆调用」兜底。
- `CodingAgent`：`setSkillEnabled` 按 Interfaces；`injectSkill` 在现有 null 判断之后加
  `if (reloadableSkill != null && reloadableSkill.isDisabled(skillName)) return text;`（注释：不注入、不发工具事件）。
- `SubmitHandler`：加 default 方法 + import。

- [ ] **Step 5: 跑测试确认绿**

Run: `mvn -pl springai-code-tui -am test -Dtest='ReloadableSkillToolTest,CodingAgentSkillInjectTest,CodingAgentSkillReloadTest,SkillCatalogTest,SkillEnablementStoreTest,SkillToolFactoryTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: PASS。

- [ ] **Step 6: 提交**

```bash
git add springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/skill/SkillToggleResult.java \
        springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/skill/ReloadableSkillTool.java \
        springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/CodingAgent.java \
        springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/seam/SubmitHandler.java \
        springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/skill/ReloadableSkillToolTest.java \
        springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/CodingAgentSkillInjectTest.java \
        springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/CodingAgentSkillReloadTest.java
git commit -m "feat: ReloadableSkillTool 运行期启停——禁用即从模型侧摘除、调用返回指路提示"
```

### Task 5: `/skills` 技能管理面板 + `/skill` 只列启用项 + 发送前守卫 + `/reload` 标记

**Files:**
- Modify: `ui/CodeTuiView.java`——字段（`:329` 附近）、`COMMANDS`（`:419-422`）、`render()`（`:702` 后）、
  `onInputKey`（`:2168` 后）、`/skills` 分支（`:2731-2735`）、`pendingSkill` 取用处（`:2869-2870`）、
  `/skill` 段（`:3619-3682`）、`reloadSkills()`（`:4938-4941`）、`printSkills()`（`:4982-4994`）、`statusLine()`（`:5453`）
- Test: `ui/CodeTuiViewSkillsPanelTest.java`（新）

**Interfaces:**
- Consumes: `SubmitHandler.skills()`（元素带 `enabled`）、`SubmitHandler.setSkillEnabled(name, enabled) → SkillToggleResult`、
  `SkillInfo(name, description, source, enabled)` 4 参构造（Task 3/4）。
- Produces（测试钩子）: `boolean managingSkillsForTest()`、`Element[] skillsManagerChildrenForTest()`。
- 文案（逐字）：
  - 面板标题：`"  技能管理（↑↓ 选择 · Enter/空格 启用/禁用 · Esc 关闭）"`；状态行：`"↑↓/kj 选择 · Enter/空格 启用/禁用 · Esc 关闭"`
  - 行：`"  " + (选中 ? "❯ " : "  ") + (enabled ? "✓" : "○") + " " + (i + 1) + ". " + name + "  [" + source + "]   " + description`
    （样式：选中 → `PICK_SEL`；未选中启用 → `PICK_ITEM`；未选中禁用 → `DIM`）
  - 脚注（超出 `SKILL_PICKER_CAP` 时）：`"  显示 " + (from + 1) + "-" + to + " / 共 " + n + " 个技能（" + 禁用数 + " 个已禁用）"`
  - `COMMANDS`：`new SlashCommand("/skills", "管理技能：启用/禁用（禁用的技能模型不可见）")`（`/skill` 仍在前）
  - 写回失败 notice：`(enabled ? "已启用 " : "已禁用 ") + name + "（仅本次运行，写回 skills.json 失败）"`
  - 未应用 notice：`"技能 " + name + " 不在当前清单中，未变更"`
  - `/skill` 全部禁用 notice：`"当前没有可用技能（已全部禁用，/skills 可启用）"`；真无技能维持 `"当前没有可用技能"`
  - 发送前守卫 notice：`"技能 " + skill + " 已禁用，本条消息未挂载它（/skills 可启用）"`
  - `/reload` 摘要：`"↻ 已重新扫描技能目录：当前 " + n + " 个技能" + (m > 0 ? "（" + m + " 个已禁用）" : "")`
  - `printSkills` 头：`"可用技能（模型会按需自动调用；○ 为已禁用，/skills 可启停）："`；禁用行：`"  ○ " + name + "  [" + source + "]  已禁用"`
  - 空清单教学提示：把现有字符串提成常量 `SKILLS_EMPTY_HINT`（内容不变），`openSkillsManager` 与 `printSkills` 共用。

- [ ] **Step 1: 写失败测试（新文件；钩子 / `SkillToggleResult` 相关编译失败 = 红）**

```java
package io.github.javaside.springai.codetui.ui;

/** /skills 技能管理面板：启停、失败反馈、忙碌可开；/skill 只列启用项 + 发送前守卫；/reload 清单带禁用标记。 */
class CodeTuiViewSkillsPanelTest {

    /** 可编程桩：清单可变；setSkillEnabled 记录调用并按策略翻转清单 / 应答。 */
    private static final class SkillsStub implements SubmitHandler {
        volatile List<SkillInfo> skills = List.of();
        final List<String> toggled = new ArrayList<>();       // 记 "name=目标启用态"
        boolean persist = true;
        boolean apply = true;
        String lastSkill;
        @Override public reactor.core.Disposable submit(String text) { return null; }
        @Override public reactor.core.Disposable submit(String text, String skillName) { lastSkill = skillName; return null; }
        @Override public List<SkillInfo> skills() { return skills; }
        @Override public SkillToggleResult setSkillEnabled(String name, boolean enabled) {
            toggled.add(name + "=" + enabled);
            if (apply) {
                skills = skills.stream()
                        .map(s -> s.name().equals(name) ? new SkillInfo(s.name(), s.description(), s.source(), enabled) : s)
                        .toList();
            }
            return new SkillToggleResult(apply, persist);
        }
    }

    private static final class RecordingSink implements ScrollbackPrinter.Sink {
        final List<String> lines = new ArrayList<>();
        @Override public void println(Text line)   { lines.add(line.rawContent()); }
        @Override public void println(String line) { lines.add(line); }
    }

    private static SkillInfo on(String name)  { return new SkillInfo(name, "描述" + name, "项目", true); }
    private static SkillInfo off(String name) { return new SkillInfo(name, "描述" + name, "项目", false); }

    private static void type(CodeTuiView v, String s) {
        for (char c : s.toCharArray()) v.feedKeyForTest(KeyEvent.ofChar(c));
    }
    private static void enter(CodeTuiView v) { v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER)); }
    private static void skills(CodeTuiView v) { type(v, "/skills"); enter(v); }
    private static CodeTuiView view(ConversationState s, SkillsStub h, RecordingSink sink) {
        return new CodeTuiView(s, h, Path.of("."), sink);
    }

    @Test
    void emptyCatalog_printsHintAndDoesNotOpen() {
        ConversationState s = new ConversationState();
        RecordingSink sink = new RecordingSink();
        CodeTuiView v = view(s, new SkillsStub(), sink);

        skills(v);
        v.tickForTest();

        assertFalse(v.managingSkillsForTest(), "无技能不弹面板");
        assertTrue(sink.lines.stream().anyMatch(l -> l.contains("当前没有可用技能") && l.contains("/reload")),
                "空清单应打教学提示（往哪放 SKILL.md、/reload），实际：" + sink.lines);
    }

    @Test
    void rowsShowEnabledAndDisabledMarkers() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"), off("beta"));
        CodeTuiView v = view(new ConversationState(), h, new RecordingSink());

        skills(v);

        assertTrue(v.managingSkillsForTest());
        String screen = ViewScreen.of(v);
        assertTrue(screen.contains("✓ 1. alpha"), "启用项应标 ✓：" + screen);
        assertTrue(screen.contains("○ 2. beta"), "禁用项应标 ○：" + screen);
        assertTrue(screen.contains("Enter/空格 启用/禁用"), "标题应说明按键：" + screen);
    }

    @Test
    void enterOnEnabledRowDisables() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"), off("beta"));
        CodeTuiView v = view(new ConversationState(), h, new RecordingSink());

        skills(v);
        enter(v);

        assertEquals(List.of("alpha=false"), h.toggled, "Enter 对启用项 = 禁用");
        assertTrue(ViewScreen.of(v).contains("○ 1. alpha"), "行内标记应即时翻转");
        assertTrue(v.managingSkillsForTest(), "切换后面板保持打开，方便连续操作");
    }

    @Test
    void spaceOnDisabledRowEnables() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"), off("beta"));
        CodeTuiView v = view(new ConversationState(), h, new RecordingSink());

        skills(v);
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.DOWN));
        v.feedKeyForTest(KeyEvent.ofChar(' '));

        assertEquals(List.of("beta=true"), h.toggled, "空格对禁用项 = 启用");
    }

    @Test
    void writeFailureShowsNotice() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"));
        h.persist = false;
        ConversationState s = new ConversationState();
        CodeTuiView v = view(s, h, new RecordingSink());

        skills(v);
        enter(v);

        assertEquals("已禁用 alpha（仅本次运行，写回 skills.json 失败）", s.notice(), "「以为记下了其实没有」必须显眼");
    }

    @Test
    void unknownSkillShowsNotice() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"));
        h.apply = false;
        ConversationState s = new ConversationState();
        CodeTuiView v = view(s, h, new RecordingSink());

        skills(v);
        enter(v);

        assertEquals("技能 alpha 不在当前清单中，未变更", s.notice());
    }

    @Test
    void escClosesPanel() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"));
        CodeTuiView v = view(new ConversationState(), h, new RecordingSink());

        skills(v);
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ESCAPE));

        assertFalse(v.managingSkillsForTest());
    }

    /** 刻意无忙碌闸门：切换只是快照替换 + 小文件写入，不摘连接不碰在飞调用。 */
    @Test
    void opensWhileBusy() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"));
        ConversationState s = new ConversationState();
        s.onTurnStarted(1);
        CodeTuiView v = view(s, h, new RecordingSink());

        skills(v);

        assertTrue(v.managingSkillsForTest(), "回合中也应能打开 /skills");
    }

    @Test
    void skillPickerListsOnlyEnabled() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"), off("beta"));
        CodeTuiView v = view(new ConversationState(), h, new RecordingSink());

        type(v, "/skill");
        enter(v);

        assertEquals(2, v.skillPickerChildrenForTest().length, "标题 + 仅启用项一行");
        assertFalse(ViewScreen.of(v).contains("beta"), "禁用项不得出现在 /skill 选择器");
    }

    @Test
    void allDisabled_skillPickerShowsNotice() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(off("beta"));
        ConversationState s = new ConversationState();
        CodeTuiView v = view(s, h, new RecordingSink());

        type(v, "/skill");
        enter(v);

        assertEquals("当前没有可用技能（已全部禁用，/skills 可启用）", s.notice());
        assertEquals(0, v.skillPickerChildrenForTest().length, "不应弹选择器");
    }

    /** 挂载后、发送前被禁用：本条消息不挂载、照常发送，并打 notice 说明。 */
    @Test
    void mountedThenDisabled_sendsWithoutSkillAndNotices() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"));
        ConversationState s = new ConversationState();
        CodeTuiView v = view(s, h, new RecordingSink());

        type(v, "/skill");
        enter(v);
        assertEquals("alpha", v.pendingSkillForTest(), "前置：已挂载");
        skills(v);
        enter(v);                                              // 面板里禁用 alpha
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ESCAPE));
        type(v, "hi");
        enter(v);

        assertNull(h.lastSkill, "已禁用的技能不得随消息发送");
        assertEquals("技能 alpha 已禁用，本条消息未挂载它（/skills 可启用）", s.notice());
    }

    /** 挂载后禁用、发送前又启用：守卫读实时状态，技能照常挂载。 */
    @Test
    void mountedThenReEnabled_sendsWithSkill() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"));
        CodeTuiView v = view(new ConversationState(), h, new RecordingSink());

        type(v, "/skill");
        enter(v);
        skills(v);
        enter(v);
        enter(v);                                              // 禁用再启用
        assertEquals(List.of("alpha=false", "alpha=true"), h.toggled);
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ESCAPE));
        type(v, "hi");
        enter(v);

        assertEquals("alpha", h.lastSkill, "发送前已重新启用 → 技能照常挂载");
    }

    /** 面板打开后清单在按键之间变短：高亮下标被夹到最后一个有效项，不抛异常。 */
    @Test
    void indexClampedWhenCatalogShrinks() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("a"), on("b"), on("c"));
        CodeTuiView v = view(new ConversationState(), h, new RecordingSink());

        skills(v);
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.DOWN));
        v.feedKeyForTest(KeyEvent.ofKey(KeyCode.DOWN));       // 高亮 c
        h.skills = List.of(on("a"));                           // 两次按键之间清单变短
        enter(v);

        assertEquals(List.of("a=false"), h.toggled, "越界下标应被夹到最后一个有效项");
    }

    @Test
    void reloadPrintsDisabledMarker() {
        SkillsStub h = new SkillsStub();
        h.skills = List.of(on("alpha"), off("beta"));
        RecordingSink sink = new RecordingSink();
        CodeTuiView v = view(new ConversationState(), h, sink);

        type(v, "/reload");
        enter(v);
        v.tickForTest();

        assertTrue(sink.lines.stream().anyMatch(l -> l.contains("○ beta") && l.contains("已禁用")),
                "禁用项应带 ○ 与「已禁用」标记，实际：" + sink.lines);
        assertTrue(sink.lines.stream().anyMatch(l -> l.contains("当前 2 个技能（1 个已禁用）")),
                "摘要行应报禁用数，实际：" + sink.lines);
    }
}
```

imports：`io.github.javaside.springai.codetui.agent.seam.SubmitHandler`、`agent.skill.SkillInfo`、`agent.skill.SkillToggleResult`、
`dev.tamboui.tui.event.KeyCode/KeyEvent`、`dev.tamboui.tui.element.Element`（照 `CodeTuiView` 的 Element import）、
`dev.tamboui.tui.text.Text`（照 `CodeTuiViewPlanTest` 的 Text import）、`org.junit.jupiter.api.Test`、
`java.nio.file.Path`、`java.util.ArrayList/List`、`Assertions.*`。桩需要 `submit(String, String)` 覆写：默认实现会丢 skillName。

- [ ] **Step 2: 跑测试确认红**

Run: `mvn -pl springai-code-tui -am test -Dtest='CodeTuiViewSkillsPanelTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: COMPILATION ERROR（`managingSkillsForTest` / `setSkillEnabled` 不存在）。

- [ ] **Step 3: 实现（CodeTuiView，按 Files 列的落点逐处改）**

- 字段 `private boolean managingSkills;`（注释：`/skills` 管理面板是否激活；与 `pickingSkill` 挂载选择器是两个面板）。
- `render()`：`scope(pickingSkill, ...)` 之后加 `scope(managingSkills, skillsManagerChildren()),`。
- `onInputKey`：`if (pickingSkill) ...` 之后加 `if (managingSkills) return onSkillsManagerKey(k);`。
- `COMMANDS`：`/skills` 描述按文案；上面「`/skill` 必须排在 `/skills` 前」的注释不动。
- `/skills` 分支：`clearInput(); openSkillsManager(); return;`（注释改为「管理面板：启停，任何时刻可开」）。
- `pendingSkill` 取用处（`pendingSkill = null;` 之后）：

```java
        if (skill != null && onSubmit.skills().stream().anyMatch(s -> s.name().equals(skill) && !s.enabled())) {
            // 挂载后、发送前被禁用：本条不挂载、照常发送。不守的话 agent 侧会静默跳过注入，用户看着 🎯 标签却没生效。
            state.setNotice("技能 " + skill + " 已禁用，本条消息未挂载它（/skills 可启用）");
            skill = null;
        }
```

- `/skill` 段：新增 `private List<SkillInfo> enabledSkills()`（`onSubmit.skills()` 过滤 `enabled()`）；`openSkillPicker` 改用它，
  空时按文案区分「真无技能」与「全部禁用」；`onSkillPickerKey`、`skillPickerChildren` 的 `list` 都改取 `enabledSkills()`。
- 新段 `// ── /skills 技能管理面板 ──`（放在 `/skill` 段之后、`/mcp` 段之前）：
  - `private void openSkillsManager()`：`onSubmit.skills()` 空 → `state.pushInfo(SKILLS_EMPTY_HINT); return;`；否则 `pickIndex = 0; managingSkills = true;`。
  - `private EventResult onSkillsManagerKey(KeyEvent k)`：`n == 0` → 关面板；Esc 关；↑↓/kj、1-9 同 `/mcp` 面板；
    `Enter` / `\r` / `\n` / 空格 → `toggleSkill(list.get(clampIndex(pickIndex, n)))`；始终 `HANDLED`。
  - `private void toggleSkill(SkillInfo s)`：`r = onSubmit.setSkillEnabled(s.name(), !s.enabled())`；`!r.applied()` → 未应用 notice；
    `!r.persisted()` → 写回失败 notice；成功不打 notice（行内 ✓/○ 即时翻转即反馈，同 `/mcp`）。
  - `private Element[] skillsManagerChildren()`：首行判空返回 `new Element[0]`；窗口化算法照 `skillPickerChildren()`
    （`SKILL_PICKER_CAP`、以高亮项为中心）；超出时脚注按文案。
  - 测试钩子 `boolean managingSkillsForTest()`、`Element[] skillsManagerChildrenForTest()`。
- `reloadSkills()`：摘要行按文案（`m` = 清单里 `!enabled()` 的个数）。
- `printSkills()`：空 → `SKILLS_EMPTY_HINT`；头与行按文案。
- `statusLine()`：`if (pickingSkill) ...` 之后加 `if (managingSkills) return text("↑↓/kj 选择 · Enter/空格 启用/禁用 · Esc 关闭").style(THINK);`。

- [ ] **Step 4: 跑测试确认绿**

Run: `mvn -pl springai-code-tui -am test -Dtest='CodeTuiViewSkillsPanelTest,CodeTuiViewBindingsTest,CodeTuiViewMcpTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: PASS。

- [ ] **Step 5: 全量回归**

Run: `mvn -pl springai-code-tui -am test`
Expected: BUILD SUCCESS，0 failures（已知 flaky `CodingAgentSpikeTest.todoTurnIdBinding` 仅在配了真机 key 时运行）。

- [ ] **Step 6: 提交**

```bash
git add springai-code-tui/src/main/java/io/github/javaside/springai/codetui/ui/CodeTuiView.java \
        springai-code-tui/src/test/java/io/github/javaside/springai/codetui/ui/CodeTuiViewSkillsPanelTest.java
git commit -m "feat: /skills 改为技能管理面板——Enter 启停、/skill 只列启用项、发送前守卫"
```

---

### Task 6: 文档同步 + 合并

**Files:**
- Modify: `springai-code-tui/docs/guide/skills.md`、`springai-code-tui/README.md:145`、`springai-code-tui/docs/implementation-map.md`
  （速查表 `:32`、§5 表 `:363-364`、面板清单 `:386`、§8.1 `Skill` 行 `:574`、§11 `:875-906`、状态文件树 `:1418`、用户级清单 `:1426-1427`）、
  `docs/superpowers/specs/2026-12-14-code-tui-skill-toggle-design.md`（状态行 + §8 提交拆分改为本计划的 5 个提交）
- Test: 无代码变更，不跑测试。

**Interfaces:** 无。

- [ ] **Step 1: `docs/guide/skills.md`**

「生效与热加载」小节之后新增「### 启用 / 禁用技能」，覆盖：`/skills` 面板按键（↑↓/kj、1-9、Enter/空格、Esc）与 ✓/○ 标记；
禁用的完整语义表（照 spec §4.3：模型看不到、调不到、`/skill` 挂不上、子 agent 同、全部禁用、headless 同）；即时生效、
`/reload` 不复活；落盘 `<项目根>/.codetui/skills.json`（给格式示例、手改规则：`version` 必须是 1、`disabled` 字符串数组、
坏文件 WARN 并按全部启用处理且原文件不动；项目级一份，不入库建议加 `.gitignore`——照 `.codetui/` 现状）；「仅本次运行」的含义。
并把该小节前一句「`/skills` 查看当前可用清单」改为「`/skills` 管理（启用/禁用），`/reload` 会把清单连同禁用标记打进 scrollback」。

- [ ] **Step 2: `README.md` 与 `implementation-map.md`**

- README `:145`：`/skills`、`/skill`：管理（启用/禁用）、指定技能。
- implementation-map：速查表「技能 / `/skill`」行加 `/skills`；§5 表 `/skills` 行改为「`openSkillsManager()`（Enter/空格 启停）| 无（启停不摘连接）」；
  「面板抽象」清单加 `/skills`；§8.1 `Skill` 行备注加「禁用项不进描述」；§11 增「**启停**」小节（store、过滤、拦截、`/skill` 守卫、
  同步切换的理由）并把「发现」段里 Builder 相关句子改为 `SkillToolFactory` + 先注册者胜的坑 + 模板副本守卫；状态文件树加
  `skills.json  技能启停（禁用名单）`；用户级清单不变（仅项目级）。
- spec：状态行改「已批准·已实现（计划：docs/superpowers/plans/2026-12-14-code-tui-skill-toggle.md）」；§8 改为本计划 Task 1–5 的 5 个提交。

- [ ] **Step 3: 文档内链接自检**

Run: `grep -n "](\.\./" springai-code-tui/docs/implementation-map.md | head`（抽查相对路径存在）与
`ls docs/superpowers/plans/2026-12-14-code-tui-skill-toggle.md docs/superpowers/specs/2026-12-14-code-tui-skill-toggle-design.md`
Expected: 都存在；新加的链接目标文件都真实存在。

- [ ] **Step 4: 提交**

```bash
git add springai-code-tui/docs/guide/skills.md springai-code-tui/README.md springai-code-tui/docs/implementation-map.md \
        docs/superpowers/specs/2026-12-14-code-tui-skill-toggle-design.md docs/superpowers/plans/2026-12-14-code-tui-skill-toggle.md
git commit -m "docs: 技能启用/禁用——guide、README、implementation-map 同步，spec 状态与提交拆分对齐计划"
```

- [ ] **Step 5: `--no-ff` 合并进 main（不推送）**

```bash
git checkout main
git merge --no-ff feature/skill-toggle -m "merge: feature/skill-toggle —— 技能启用/禁用（/skills 管理面板）+ 同名技能路由修复"
git log --oneline -8
```

Expected: 一个 merge 提交 + 其下 7 个提交（docs 设计稿 / fix / feat ×4 / docs 同步）；`git status` 干净。
