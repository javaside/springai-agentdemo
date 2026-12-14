# code-tui 技能启用 / 禁用 设计

- 日期：2026-12-14
- 状态：已批准·已实现（计划：docs/superpowers/plans/2026-12-14-code-tui-skill-toggle.md）
- 模块：`springai-code-tui`；分支 `feature/skill-toggle`
- 关联：[implementation-map §11 技能](../../../springai-code-tui/docs/implementation-map.md#11-技能)、[guide/skills.md](../../../springai-code-tui/docs/guide/skills.md)

## 1. 背景与目标

现状：六层目录扫到的技能**全部**烘进 `Skill` 工具描述（`<available_skills>`，每条 name + 整份 frontmatter），
模型据此自动调用。装了几十个技能后（本机 2026-12-14 实测 55 个），每回合都为用不上的技能付上下文，
模型还会被不相关的 description 牵着调用。目前没有任何开关——不想要的技能只能删目录。

目标：在 code-tui 里**随时禁用 / 启用**某个技能。禁用 = 模型看不到（不在 `<available_skills>`）、
调不到（`Skill` 工具返回指路提示）、`/skill` 挂不上；随时能再打开；状态跨进程记住。

用户已拍板：

| 决策点 | 结论 |
|---|---|
| 操作入口 | `/skills` 改成 `/mcp` 式管理面板（↑↓ 选择、Enter/空格 启停）；`/skill` 仍只做挂载、只列启用项 |
| 持久化 | 仅项目级 `<root>/.codetui/skills.json`（同 `model.json` / `thinking.json` 约定） |
| 顺带修 bug | 「同名技能列表显示项目级、工具却路由到用户级」一起修，单独一个提交 |

## 2. 范围

**做**：`SkillEnablementStore`（落盘）；`SkillCatalog` 按禁用集过滤并改按胜出目录构建工具；
`ReloadableSkillTool.setDisabled` + 调用拦截；`SkillInfo.enabled`；`CodingAgent`/`SubmitHandler` 门面；
`/skills` 管理面板；`/skill` 只列启用项 + 发送前守卫；`/reload` 清单带禁用标记；文档同步。

**不做**：用户级禁用清单（跨项目一份）；按子 agent 分别启停；`/skill` 面板内启停；启停事件写进会话历史；
批量启停键；headless 命令行开关（`-p` 读同一个 `skills.json`，无需单独入口）；启用/禁用以外的技能属性。

## 3. 已核实的事实（证据可复跑）

库 `org.springaicommunity:spring-ai-agent-utils:0.14.0`（`~/.m2/repository/org/springaicommunity/spring-ai-agent-utils/0.14.0/`，
下同 `-sources.jar`）：

1. `SkillsTool$Builder` 只有四种喂法（`javap -p` 输出）：`addSkillsResources/addSkillsResource`、
   `addSkillsDirectory(String)`、`addSkillsDirectories(List)`、`addSkill(String name, String description, String content)`。
   **没有 `addSkill(Skill)`**。`addSkill` 构造的是 `new Skill("", Map.of(name, description), content)`——
   `basePath` 为空，`SkillsFunction.apply` 不会前置 `Base directory for this skill: …` 那行，其余 frontmatter 也丢。
2. `Skills.loadDirectory(root)` 用 `Files.walk` **递归**找所有名为 `SKILL.md` 的文件，
   `basePath = path.getParent()`（SKILL.md 所在目录）。所以把「某个技能自己的目录」喂回 Builder
   **并不**等于「恰好装载那一个」：该目录下子目录里的 `SKILL.md` 会一并装回（嵌套布局下被禁用的
   子技能会从父技能的目录漏回来）。本机三处用户层共 79 个 `SKILL.md`、嵌套 0 个（2026-12-14
   `find -mindepth 3` 实测），但方案不该建立在这个巧合上——这是 §5.1 否决 A 的理由。
3. `SkillsTool.uniqueByName` 是 `unique.putIfAbsent(skill.name(), skill)`——**先注册者胜**；
   `toSkillsMap` 基于去重后的列表，故工具描述与调用路由都指向先注册的那个。
   `SkillCatalog.load` 现在按「用户兼容 → 用户自有 → 项目兼容 → 项目自有」的顺序把**整层目录**喂给 Builder，
   同名技能两处都装时，工具描述与调用都是**用户级**那份；而 `SkillCatalog` 自己的 `LinkedHashMap.put`
   是后胜ち，`/skills` 列表显示的是**项目级**——与「项目 > 用户」相反（现有测试只断言了列表，没断言路由）。
4. `ReloadableSkillTool` 是实例恒定代理，`decoratedList` 里放的是同一个实例——**子 agent 与主 agent 共用**，
   在这一处过滤即对两边同时生效（`AgentTools.build` 装配，无需改）。
5. 每次请求 Spring AI 都重新调 `getToolDefinition()`（`DefaultToolCallingManager.resolveToolDefinitions`，
   见 `ReloadableSkillTool` 类注释）——启停只需原子换快照，不必重建 ChatClient。
6. `SkillFrontmatterRepair.repairAvailableSkills` 只替换**匹配到的** `<skill>` 块、`fixed == null` 即跳过——
   修复表里有禁用技能的条目而描述里没有该块时，自然不命中，无需改动。
7. `.codetui` 目录（除 memory/sessions/artifacts）在 `DangerousPaths` 写检查链里：模型用 Write 改
   `skills.json` 会被询问；启停只走面板，不经模型工具。
8. `SkillsTool.Builder.build()` 的全部实质（sources jar）是：
   `FunctionToolCallback.builder("Skill", new SkillsFunction(toSkillsMap(uniqueSkills), workspace)).description(TOOL_DESCRIPTION_TEMPLATE.formatted(skillsXml)).inputType(SkillsInput.class).build()`，
   其中 `skillsXml = uniqueSkills.stream().map(Skill::toXml).collect(joining("\n"))`。
   `SkillsFunction`（两个 public 构造）、`SkillsInput`（public record）、`Skill.toXml()` 都是 public；
   **只有 `TOOL_DESCRIPTION_TEMPLATE` 是 private static final**（约 20 行、含一个 `%s` 占位）。
   即：绕过 Builder 自己构建是库支持的公开面，唯一要抄的是那段模板。

## 4. 用户可见行为

### 4.1 `/skills` 管理面板

- 无技能：不弹面板，照旧打一行教学提示（往哪放 `SKILL.md`、`/reload`）。
- 有技能：面板标题「技能管理（↑↓ 选择 · Enter/空格 启用/禁用 · Esc 关闭）」，每行
  `✓|○  n. 名字  [来源]   描述`，`✓` 启用、`○` 禁用；禁用行非高亮时置灰。可见窗口沿用 `SKILL_PICKER_CAP`，
  超出时脚注「显示 a-b / 共 n 个技能（m 个已禁用）」。
- 按键：↑↓/kj 移动、1-9 移动高亮、Enter/空格 切换当前行、Esc 关闭；**始终 HANDLED**（本地选择器纪律）。
- **刻意无忙碌闸门**（与 `/mcp` 不同）：切换 = 同步全量重扫（六层目录 + 重建工具）+ volatile 快照替换 + 一个小文件
   写入，不摘连接不碰在飞调用；回合中禁用，模型下一次请求即看到新清单，若它恰在这之间调了刚禁用的技能，
   拿到的是 §4.3 的指路提示。**同步跑在 UI 线程是我的取舍**：`/reload` 本就是同步全扫，几十个小文件本机几十毫秒，
   口径一致；不为网络家目录改后台线程（那会让「✓/○ 即时翻转」变成等待）。
- 切换失败反馈（同 `/mcp` 的 `persisted()` 语义）：写回失败 → notice「已禁用 X（仅本次运行，写回 skills.json 失败）」；
   名字不在清单（桩路径/清单已变）→ notice「技能 X 不在当前清单中，未变更」。成功时行内 ✓/○ 即时翻转，不另打 notice。
- 回合中也能开（同上理由）。

### 4.2 `/skill` 挂载与 `/reload`

- `/skill` 选择器**只列启用项**；全部禁用时提示「当前没有可用技能（已全部禁用，/skills 可启用）」。
- 挂载后、发送前被禁用（挂载 → 开 `/skills` 禁用它 → Esc → 发送）：本条消息**不挂载**照常发送，
  notice「技能 X 已禁用，本条消息未挂载它（/skills 可启用）」。排队消息带的技能走 §5.4 的 agent 侧守卫（静默不注入）。
- `/reload` 打印的清单：禁用项用 `○` 且行尾标「已禁用」；摘要行在有禁用项时追加「（m 个已禁用）」。

### 4.3 禁用的完整语义

| 对象 | 禁用后 |
|---|---|
| `Skill` 工具描述 `<available_skills>` | 不含该技能（上下文随之变小） |
| 模型调 `Skill("X")` | 返回「技能 X 已被用户禁用（/skills 面板可启用），不要重试，按无此技能处理。」 |
| `/skill` 手动挂载 | 不可挂（§4.2） |
| 子 agent 的 `Skill` | 同主 agent（同一实例） |
| 全部禁用 | 代理退化为空 `Skill` 工具（沿用「始终注册」），描述 `(当前无可用技能)`，调用提示「已全部禁用，/skills 可启用」 |
| headless `-p` | 读同一个 `skills.json`，同样遵守 |

启停即时生效、无需 `/reload`、无需重启。`/reload` 重扫后禁用集**保持**（禁用状态与目录内容是两回事）。

## 5. 实现方案

### 5.1 备选与否决理由

| 方案 | 做法 | 结论 |
|---|---|---|
| **D. 从去重后的 `Skill` 表直接构建**（采用，用户拍板） | `SkillCatalog` 扫描去重得到胜者 → 只把**启用的胜者**喂给新 `SkillToolFactory`，后者照 §3.8 用库公开的 `SkillsFunction` + `FunctionToolCallback` 构建 | 模型侧零残留；嵌套布局不漏；只读一次盘（消灭「两次读之间目录被删」的竞态）；顺手修 §3.3；禁用即省上下文。代价：抄一份模板，用守卫测试钉住 |
| A. 按胜出目录逐个喂 Builder | 去重后把启用的胜者目录喂 `addSkillsDirectory` | 嵌套 `SKILL.md` 会随父目录漏回（§3.2）；每个技能读两次盘；修 §3.3 靠「只传胜者」间接达成 |
| B. 代理层包装 | Builder 仍喂整层；代理用正则从描述里删 `<skill>` 块、`call` 拦截 | 描述是拼出来的 XML，按名做正则手术脆弱（`SkillFrontmatterRepair` 已被迫做过一次）；禁用项仍在 delegate 的 map 里；修不了 §3.3 |
| C. 程序化注册 `addSkill(name, desc, content)` | 逐个注册启用项 | 丢 `basePath` 与其余 frontmatter（§3.1），技能附带文件的路径断掉 |

### 5.2 `SkillEnablementStore`（新，`agent.skill`）

文件 `<root>/.codetui/skills.json`：

```json
{ "version" : 1, "disabled" : [ "hyperframes", "brainstorming" ] }
```

- `inMemory()` / `load(Path root)`（root 为 null → inMemory）/ `fileFor(root)`。
- `Set<String> disabled()`（不可变、插入序）；`boolean setDisabled(name, disabled)` 返回**是否变化**（同态 no-op）；
  `boolean save()`（inMemory 恒 true）。全部 `synchronized`。
- 读：文件缺失 → 空且静默；根非对象 / `version` ≠ 1 / `disabled` 存在但非字符串数组 / 重复键
  （`STRICT_DUPLICATE_DETECTION`）→ **整文件非法**：WARN「技能启停配置 {} 不是合法配置（{}），本次按全部启用处理」+ 空集，
  **原文件不动**（照 `ThinkingConfigStore`）。不校验名字是否存在于目录（目录可能暂时不在；名字大小写敏感）。
- 写：tmp + `ATOMIC_MOVE`（不支持则降级），失败 WARN + 返回 false。**不做** `copyPosixPermissions`
  （这不是授权文件，与 `permissions.json` 的理由不成立）。

### 5.3 `SkillCatalog` / `SkillInfo` / `ReloadableSkillTool`

- `SkillInfo` 增第 4 字段 `boolean enabled`；保留 3 参构造（`enabled=true`），现有 4 处测试调用不动。
- `SkillCatalog.load(projectRoot, homeDir, Set<String> disabled)` 成为唯一实现；`load(projectRoot, homeDir)`
  保留为「全部启用」便捷重载（现有 11 处测试调用不动）；`load(Path)` 与 `ReloadableSkillTool` 的 Supplier 一起删改；
  `homeDir()` 改包级可见。
- 去重 map 的值改为库 `Skill`（要 `basePath`），后胜ち不变；`SkillInfo` 由胜者 + 禁用集生成。
- 构建工具改走新 `SkillToolFactory`（包级，`agent.skill`）：输入**启用的胜者**（保持胜者顺序），输出名恒为 `Skill`
  的 `ToolCallback`——照 §3.8 用 `SkillsFunction(Map.copyOf(name→Skill))` + `FunctionToolCallback.builder` 构建，
  XML 仍由库的 `Skill.toXml()` 生成；模板是库里 `TOOL_DESCRIPTION_TEMPLATE` 的**逐字副本**，文件头注明来源与
  库版本（同 `MemoryPrompt` 覆盖文件的纪律，升级时复核）。`SkillCatalog` 不再二次读盘、不再碰 Builder。
  胜者为空或全部禁用 → `tool() == null`。
- `ReloadableSkillTool`：生产构造内部 `SkillEnablementStore.load(projectRoot)`（它本就自包含装载，不另在
  `CodeTuiApplication` 建再注入——**我的取舍**）；`forTest(root, home)` 用 inMemory；新增包级
  `forTest(root, home, store)` 供持久化测试。`Snapshot` 增 `Set<String> disabled`（从 infos 派生，只含当前清单内的）。
  `reload()` 的空 delegate 文案区分「目录为空」与「已全部禁用」。
- `SkillToggleResult(boolean applied, boolean persisted)`（新 record，跨 seam 同 `McpRegistry.ToggleResult` 先例）。
  `setDisabled(name, disabled)`：名字不在清单 → `(false, false)`、store 不动；否则
  `changed = store.setDisabled(...)` → `changed` 则 `reload()` → `persisted = !changed || store.save()`。
- `call` 两个重载：Jackson 解析 `{"command":…}`，名字在 `snapshot.disabled()` → 返回 §4.3 提示；解析失败原样转发。
- `isDisabled(name)`：供 `CodingAgent.injectSkill` 守卫。

### 5.4 `CodingAgent` / `SubmitHandler` / `CodeTuiView`

- `CodingAgent.skills()` 签名不变（元素带 `enabled`）；`setSkillEnabled(name, enabled)`：`reloadableSkill == null`
  （桩路径）→ `(false, false)`，否则委托。`injectSkill` 首行加守卫：技能已禁用 → 原样返回 text（不发工具事件、
  不把「Skill not found」包进 `<skill_instruction>`）。
- `SubmitHandler`：`default SkillToggleResult setSkillEnabled(String name, boolean enabled) { return new SkillToggleResult(false, false); }`。
- `CodeTuiView`：`boolean managingSkills` + `scope(managingSkills, skillsManagerChildren())` + `onInputKey` 前置分派 +
  `statusLine()` 一行（四件套）；`/skills` 分支改 `openSkillsManager()`；`/skill` 三处改用 `enabledSkills()` 过滤；
  `pendingSkill` 取用处加禁用守卫 + notice；`printSkills()` 加标记；`COMMANDS` 里 `/skills` 描述改
  「管理技能：启用/禁用（禁用的技能模型不可见）」，`/skill` 仍须排在前面。测试钩子 `managingSkillsForTest()`、
  `skillsManagerChildrenForTest()`。

## 6. 测试（先红后绿）

| 类 | 用例 |
|---|---|
| `SkillToolFactoryTest`（新） | **模板守卫**：反射读 `SkillsTool.TOOL_DESCRIPTION_TEMPLATE`，断言与副本逐字相等（库改了模板 → 红）；**等价性**：同一批技能下，工厂产物的 name / inputSchema / description / `call` 结果与 `SkillsTool.builder().addSkillsDirectory(层目录).build()` **逐字相等**（无重名时二者本就应同构）；**嵌套布局**：父技能启用、子目录里的 `SKILL.md` 禁用 → 描述不含子技能、`call` 返回禁用提示 |
| `SkillCatalogTest` | 禁用项不进工具描述、`skills()` 仍列出且 `enabled=false`；全部禁用 `tool()==null`；**同名两处 → `tool().call(name)` 返回项目级正文且描述含项目级 description**（修 §3.3 的守卫，先在旧实现上看红） |
| `SkillEnablementStoreTest` | 往返；缺失静默；坏 JSON / 错 version / 非字符串元素 / 重复键 → 空集 + WARN（logback `ListAppender` 断言，照 `ThinkingConfigStoreTest`）；同态 `setDisabled` 返回 false；inMemory `save()` 恒 true |
| `ReloadableSkillToolTest` | 禁用后描述不含、`call` 返回指路提示、再启用恢复；全部禁用名仍为 `Skill` 且提示「全部禁用」；未知名字 `(false,false)` 且文件不写；**生产构造 + 真实 store：禁用 → 新实例仍禁用** |
| `CodingAgentSkillInjectTest` | 已禁用的挂载技能不注入、不调工具 |
| `CodeTuiViewSkillsPanelTest`（新） | 空清单不弹面板打教学提示；行含 ✓/○；Enter/空格 调 `setSkillEnabled(name, !enabled)`；`persisted=false` → notice；`applied=false` → notice；Esc 关闭；忙碌时仍可开；`/skill` 只列启用项；全部禁用提示；挂载后禁用再发送 → 不挂载 + notice |
| 回归 | `CodeTuiViewBindingsTest`（3 参 `SkillInfo`）与既有技能测试全绿 |

## 7. 文档

`docs/guide/skills.md`（新增「启用 / 禁用」小节：面板按键、语义表、`skills.json` 格式与坏文件行为、全部禁用、headless）；
`README.md` 命令表一行；`docs/implementation-map.md`：§11（构建方式改为「去重胜者 → `SkillToolFactory`」+ 先注册者胜的坑 +
模板副本守卫 + 启停小节）、§5 表 `/skills` 行与面板清单、§8.1 `Skill` 行、状态文件树加 `skills.json`、速查表。

## 8. 提交拆分（同一分支，`--no-ff` 合并 main，不推送）

按「一次提交只做一件事」落成 5 个代码提交（实施计划 Task 1–5，比初稿的 3 个更细，各自独立可审）：

1. `fix:` 同名技能路由到用户级——SkillsTool 改从去重后的 Skill 表直接构建（新 `SkillToolFactory`；守卫 + 模板守卫 +
   等价性测试红 → 绿）
2. `feat:` 技能启停状态落盘——SkillEnablementStore（`<root>/.codetui/skills.json`）
3. `feat:` SkillCatalog 按禁用集过滤——禁用项不进 Skill 工具、清单标 `enabled=false`
4. `feat:` ReloadableSkillTool 运行期启停——禁用即从模型侧摘除、调用返回指路提示（含 `SkillToggleResult`、
   `CodingAgent`/`SubmitHandler` 门面、`injectSkill` 守卫）
5. `feat:` /skills 改为技能管理面板——Enter 启停、/skill 只列启用项、发送前守卫

外加首尾各一个 `docs:` 提交（设计稿与计划 / 文档同步）。

## 9. 留给实现者

面板行的具体样式常量（`PICK_SEL` / `PICK_ITEM` / `DIM` 的组合）、`skills.json` 的 pretty-print 与否、
测试方法的命名与组织。均不改变上述行为。
