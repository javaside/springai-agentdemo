# 自定义 Agent 预设 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 用统一声明定义内置、用户和项目 Agent，切换后下一回合生效。

**Architecture:** 解析和选择不依赖搜索；回合装配仅向[工具计划](2026-12-29-tool-search.md)的 ToolPlanner 交付范围与加载偏好。提示词使用实际可用能力。

**Tech Stack:** Java 17、Markdown、YAML Front Matter、JUnit、TamboUI。

**Spec:** [Agent 预设](../specs/2026-12-29-agent-presets-design.md)

## Global Constraints

路径相对 `springai-code-tui/src/main/java/io/github/javaside/springai/codetui/`；测试在 `src/test/java` 同包。每项以 `mvn -pl springai-code-tui -am test -Dtest='T' -Dsurefire.failIfNoSpecifiedTests=false` 替换 T 为该项测试类，先见目标断言红，再确认非零测试且无失败；只提交该项文件。预设不授予权限，不替换项目约束，不运行 YAML 脚本。

## Review Focus

- 省略、空数组和继承覆盖不能混同（1）。
- 同名跨项目选择及确认后修改正文（2）。
- 关闭记忆不能清除历史或遗留自动记忆指令（3）。
- 后台派发不随全局选择改变；撤销仍有效（3）。
- 无 MCP、无搜索时第四份定义仍可选择（4）。

### Task 1. 定义与解析

- [ ] `agent/preset/AgentPresetTest.java` 用设计中的 teacher、review 和继承 minimal 的六工具定义，断言 `assertEquals(6, resolved.direct().size())`、`assertTrue(empty.include().isEmpty())`、`assertThrows(IllegalArgumentException.class, () -> parse(conflict))`。覆盖重复键、未知字段、非内置父项、null、空正文。
- [ ] 跑 `AgentPresetTest` 验证未解析继承或空集合而红。
- [ ] 新建 `agent/preset/{AgentPreset,PresetLoader}.java`，`PresetLoader.parse(String markdown, Map<String,AgentPreset> roots): AgentPreset`，按设计逐叶覆盖及列表替换；根定义在模块 `src/main/resources/presets/{minimal,dev,all}.md`，走同一解析器。用户正文按纯文本追加。
- [ ] 复跑通过，提交 `feat: 解析声明式 Agent 预设与有限继承`。

### Task 2. 注册、选择与信任

- [ ] `agent/preset/PresetRegistryTest.java` 临时用户目录和两个项目同名定义，断言 `assertFalse(changed.trusted())`、`assertEquals(before, registry.current())`（重载失败），确认新回合拒绝使用已变化的项目定义，未确认、非交互、项目切换均不得静默激活。
- [ ] 跑 `PresetRegistryTest`，观察旧选择无法区分来源的失败。
- [ ] 新建 `agent/preset/PresetRegistry.java`，`current(): AgentPreset`、`list(): List<AgentPreset>`、`select(String id, boolean persist): void`、`reload(): void`。读取设计规定的两个目录，校验后原子替换；用户侧存来源、项目根、路径与已确认内容版本；确认绑定实际生效内容，失效后阻止派发，不能静默退回 dev。
- [ ] 复跑通过，提交 `feat: 隔离预设来源与项目确认状态`。

### Task 3. 回合装配与能力联动

- [ ] `agent/PresetTurnTest.java` 验证记忆四组合、TodoWrite 三状态、技能手动入口、子任务空交集和切换中撤销。断言 `assertEquals(devTools, teacherTools)`、`assertNotEquals(devPrompt, teacherPrompt)`、`assertFalse(minimalPrompt.contains(memoryMarker))`、`assertEquals(0, disjointTools.size())`。
- [ ] 跑 `PresetTurnTest,ToolSearchWireTest`，观察静态绑定的说明或工具残留。
- [ ] 新增 `agent/preset/PresetTurn.java`，`capture(AgentPreset preset): PresetTurn` 冻结版本、身份、上下文和能力。修改 `agent/{AgentTools,CodingAgent}.java` 和 `agent/subagent/SubagentRunner.java`，先求范围及加载偏好，再按实际状态组合说明；工具禁止、手动命令和技能列表范围一致。父回合快照传入子派发，保留子角色与实时授权；不换模型、不删历史。
- [ ] 复跑通过，提交 `feat: 按回合装配角色、上下文与能力`。

### Task 4. CLI 与 TUI

- [ ] `ui/PresetSelectorTest.java`、`PresetArgsTest.java` 验证 `assertTrue(options.contains("teacher"))`、`assertEquals("dev", defaultId)`；覆盖未知 ID、命令行非持久覆盖、选择器取消、忙时拒绝、切换后的统计归属。
- [ ] 跑 `PresetSelectorTest,PresetArgsTest`，观察参数或补全缺失。
- [ ] 在 `CodeTuiApplication.java`、`ui/CodeTuiView.java` 接入 `--preset`、`/preset [id]`、`/reload`、`/context`，选择器和补全读取同一注册表。展示项目来源及生效内容，用户明确确认后激活。模块 README 增补 teacher 示例和升级说明。
- [ ] 复跑通过后执行 `mvn -pl springai-code-tui -am test`，再执行 `mvn -DskipTests package`。检查 dev→minimal→all、无 MCP、项目重载、恢复/分叉；通过后提交 `feat: 接入预设选择与下一回合切换`。
