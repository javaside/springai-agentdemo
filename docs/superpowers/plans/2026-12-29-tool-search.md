# 通用工具搜索 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 不依赖预设，允许用户把任意已授权工具配置为按需发现。

**Architecture:** 目录保留装饰回调，纯策略产生派发清单，Advisor 仅检索候选。主子共用决策、隔离发现状态。

**Tech Stack:** Java 17、Spring AI、Lucene、JUnit、Maven。

**Spec:** [通用工具搜索](../specs/2026-12-29-tool-search-design.md)

## Global Constraints

路径相对 `springai-code-tui/src/main/java/io/github/javaside/springai/codetui/`，测试同包放 `src/test/java`。每项以仓库根目录命令执行两次（替换 T 为该项类名列表）：`mvn -pl springai-code-tui -am test -Dtest='T' -Dsurefire.failIfNoSpecifiedTests=false`。红必须命中目标断言，绿须确认测试数非零且无失败，逐项仅提交对应文件。禁止联网测试默认运行、明文密钥、扩大授权、修改无关文件。

## Review Focus

- 空交集不能变成全部（2）。
- 单条服务重载同名换代，旧工具失效（3）。
- 搜索关闭与拒绝同时出现，拒绝优先（2）。
- 同批猜名不能执行（1、3）。
- 入口选择与候选数量无关（4）：先验证极简四项、显式选中空池搜索、排除时不提升候选，观察旧断言红；改目录、派发和成本统计后复跑 ToolSearchWireTest、ToolPlannerTest、PresetPolicyMatrixTest，绿后提交。

### Task 1. 锁定官方机制的边界

- [ ] 扩展 `agent/mcp/OfficialDiscoveryTest.java` 与 `OfficialDiscoveryWireTest.java`，复用脚本模型跑原生、最小常驻扩展、现有路径。用 `assertEquals(List.of(SEARCH), m.names(0))` 校验原生首包，混合路径断言保留 Read，`assertEquals(0, m.executions.get())` 校验同批猜名。覆盖流式和阻塞。
- [ ] 跑 `OfficialDiscoveryTest,OfficialDiscoveryWireTest`，记录纯原生无法保持混合常驻的失败断言及请求体差异。
- [ ] 在测试夹具最小适配选定路径，保留原生对照；不按工具名模拟执行。记录索引复用、历史污染和授权差异。
- [ ] 复跑同组，确认通过；提交 `test: 固定通用工具发现的官方循环边界`。

### Task 2. 目录、规则与配置

- [ ] 新增 `agent/discovery/ToolPlannerTest.java`、`ToolSettingsTest.java`，扩展 `agent/mcp/McpConfigLoaderTest.java`。断言 `assertTrue(empty.direct().isEmpty())`、`assertTrue(empty.candidates().isEmpty())`、`assertEquals(List.of("Grep"), names(enabled.candidates()))`；覆盖关闭、拒绝、显式延迟、参数 DENY、白名单、隐藏及重名。
- [ ] 跑 `ToolPlannerTest,ToolSettingsTest,McpConfigLoaderTest`，验证旧默认不能区分省略和 direct。
- [ ] 在 `agent/discovery/` 新建 `ToolSettings.load(Path): ToolSettings`、`ToolPlanner.plan(List<Entry>, Scope, ToolSettings, Preferences): Plan`，类型为 ToolPlanner 内嵌不可变记录，Entry 含回调、来源、归属、代次；Scope 区分未限制与明确空；Preferences 提供来源和点名加载偏好；Plan 返回 direct、candidates、excluded 和决策原因。按设计三步决策，不引入预设。`agent/mcp/McpServerConfig.java` 和 `McpConfigLoader.java` 保留未指定状态，覆盖两种传输；配置文件 `~/.codetui/tools.json` 读取设计示例字段，缺省开启、lucene、5，未指定策略时沿用已有环境配置，拒绝非法值。
- [ ] 复跑同组通过，提交 `feat: 统一工具目录和加载策略解析`。

### Task 3. 接入真实主子派发

- [ ] `agent/ToolSearchWireTest.java` 新增无 MCP 延迟 Grep、同批猜名、拒绝、重载撤销及并发用例。断言 `assertFalse(first.contains("Grep"))`、`assertTrue(next.contains("Grep"))`（比较请求工具名集合），重置后再次不可见。旧回调和同名替代回调调用数均为零。
- [ ] 跑 `ToolSearchWireTest,McpDiscoveryAdvisorTest,OfficialDiscoveryWireTest`，见内置工具首包仍常驻而红。
- [ ] 修改 `agent/AgentTools.java`、`CodingAgent.java`、`subagent/SubagentRunner.java` 与 `mcp/{McpRegistry,McpDiscoveryAdvisor}.java`（均在 agent 下）。从 defaultTools 移出已装饰回调，MCP 仅提供目录快照；主回合与每个子派发消费 Plan，按内置工具选择入口，仅有候选时挂发现循环，搜索生命周期不依赖 MCP。沿用原身份、Hooks、限流及降级配置，返回与执行前验证撤销和代次，隔离索引并关闭派发资源。
- [ ] 同组及 `OfficialDiscoveryScopeTest,OfficialDiscoverySessionTest` 通过，提交 `feat: 主子派发统一按需发现工具`。

### Task 4. 可观测性、迁移与选型

- [ ] `agent/ToolSearchWireTest.java` 和 `ui/ToolStatusTest.java` 断言 `assertTrue(selectedEmptySearchCost > 0)`、`assertFalse(display.contains(secretMarker))`，比较首包真实名称与工具统计；跑 `ToolSearchWireTest,ToolStatusTest`，观察缺少加载原因。
- [ ] 在 `agent/session/ToolTurn.java`、`agent/CodingAgent.java`、`ui/CodeTuiView.java` 接入 `/tools`、`/context`，展示规则来源、候选与实发统计。更新模块 `docs/guide/mcp.md` 的省略和显式 direct 迁移说明。复跑同组通过。
- [ ] 跑 `mvn -pl springai-code-tui -am test`，无失败后提交 `feat: 展示工具决策与派发成本`。推广默认值前固定对照任务、模型和次数；真实模型须获准，未测不宣称收益。开发预设不再区分首次启动与显式选择；回归覆盖预设覆盖工具和服务偏好、隐藏与拒绝不可覆盖。记录任务完成率、误调用、请求数、总输入、缓存、费用及延迟，按设计门槛选择实现。
