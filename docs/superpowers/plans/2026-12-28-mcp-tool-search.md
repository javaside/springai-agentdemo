# P0.2 MCP 工具按需发现 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 仅将授权且已发现的 deferred 工具按原名加入后续请求。

**Architecture:** 每次提交或派发创建独立的搜索回调，绑定筛选后的候选。在 ChatModel 发送和 ToolCallingManager 执行两个入口使用同一快照规则，批内不扩权。先用真实 Spring AI 工具循环验证可行性，再接生产配置。

**Tech Stack:** Java 17、仓库现有 Spring AI、JUnit 5、Maven。

**Spec:** [按需发现设计](../specs/2026-12-28-mcp-tool-search-design.md)

## Global Constraints

不新增依赖、不推迟连接、不裁历史、不改写共享 options、不引入 ToolInvoke。保留审批、Hooks、限流、工具事件和原回调。Java 路径相对 `springai-code-tui/src/{main,test}/java/io/github/javaside/springai/codetui/`。不修改试用版本号或 demo。每次测试使用离线环境。

## Review Focus

- 同批搜索后猜名不能执行，下一次请求才可执行。
- 并行派发、重试和下一回合不共享授权状态。
- 项目非法配置不可重新暴露同名用户服务。
- 点名直供不得压过 hidden、禁用或 deny，后台上下文不能丢。
- 实际 HTTP 工具表保留内置工具且无重复；待发现成本不能算为直接占用。

---

定向命令（各步在仓库根执行 `check '测试名'`，确认 Surefire 确实运行指定测试）：

```bash
check() {
  mvn -pl springai-code-tui -am test -Dtest="$1" -Dsurefire.failIfNoSpecifiedTests=false
}
```

### Task 1: 先验证双入口快照

- [ ] 新建 `agent/mcp/ToolSearchLoopTest.java`，用真实 ChatClient、TurnToolLimitWiring 和脚本模型分别走 call/stream。断言初次 `assertFalse(names.contains("mcp__demo__read"))`、搜索同批猜名 `assertEquals(0, executions.get())`、下次请求含原名且执行一次、新派发恢复初态。并行和重试复用测试夹具。
- [ ] `check 'ToolSearchLoopTest'`，确认静态工具表不会给下一请求添加目标，记录失败断言。
- [ ] 在 `agent/mcp/ToolSearch.java` 提供 `static Prompt visible(Prompt prompt)` 和回合级测试所需的最小查询能力；`agent/mcp/DiscoveryChatModel.java` 封装 call/stream，`agent/tools/ResilientToolCallingManager.java` 在调用 delegate 前冻结执行表。无搜索回调时原样返回。若选项复制损失原生类型或执行表不同步则停下，不靠全量注册兜底。
- [ ] 同命令转绿，提交 `feat: 为模型请求和工具执行提供回合级快照`。

### Task 2: 服务配置及快照

- [ ] `agent/mcp/McpConfigLoaderTest.java`、`McpRegistryReloadTest.java`、`McpRegistryTest.java` 覆盖两种传输、默认 direct、非法项目覆盖、策略变化、禁用和 hidden。断言 `assertTrue(reg.activeTools().isEmpty())`（仅 hidden 或 deferred 时）。
- [ ] `check 'McpConfigLoaderTest,McpRegistryReloadTest,McpRegistryTest'` 确认失败。
- [ ] 修改同包 `McpServerConfig.java` 两个 record，增加 `Exposure exposure()` 和旧构造兼容；`McpConfigLoader.java` 校验非法值并安全诊断；`McpRegistry.java` 增加 `List<ToolGroup> toolGroups()`，锁内只复制启用、非隐藏来源和已装饰工具，更新重载判等。
- [ ] 复跑转绿并提交 `feat: 支持 MCP 服务级工具暴露策略`。

### Task 3: 搜索与授权筛选

- [ ] `agent/mcp/ToolSearchTest.java` 验证按来源、名称、说明匹配，精确名优先，`assertEquals(5, hits.size())`，空查询、无匹配、重复不扩表；验证白名单、deny、无候选不注册搜索。
- [ ] `check 'ToolSearchTest,ToolSearchLoopTest'` 确认失败。
- [ ] 完善 `ToolSearch.java` 的 `String call(String input)`；`McpRegistry.java` 新增 `List<ToolCallback> toolsForDispatch(Predicate<String> allowed, boolean explicitlySelected)`，先筛权限再分组，显式白名单直供。让搜索入口走已有装饰链，避免装饰后丢失快照身份。
- [ ] 复跑转绿并提交 `feat: 按授权范围搜索延迟工具`。

### Task 4: 接入主、子 Agent

- [ ] 在 `agent/mcp/ToolSearchDispatchTest.java` 覆盖主回合与并行子任务隔离、旧配置无搜索、后台拒绝、Hooks 拦截、点名直供、重载后不再暴露；拒绝时 `assertEquals(0, executions.get())`。
- [ ] `check 'ToolSearchDispatchTest,ToolSearchLoopTest'` 确认失败。
- [ ] `agent/CodingAgent.java` 每次提交取派发工具；`agent/AgentTools.java` 与 `agent/subagent/SubagentRunner.java` 接入模型包装，复用原 allow/deny 规则和完整 toolContext。不要将搜索实例挂共享客户端。
- [ ] 复跑转绿并提交 `feat: 主回合与子派发独立发现 MCP 工具`。

### Task 5: 计量及配置指南

- [ ] `agent/CodingAgentContextTest.java`、`ui/ContextUsageTest.java` 断言直接、待发现分列，未计入直接成本，hidden 不显示，状态栏不触发估算。
- [ ] `check 'CodingAgentContextTest,ContextUsageTest'` 确认失败。
- [ ] `agent/CodingAgent.java` 的 `toolCosts()` 使用同源分组，计入搜索入口；按需修改 `agent/session/ToolCost.java`、`ui/ContextUsage.java`。更新模块 `docs/guide/reference.md` 示例及重置语义。
- [ ] 复跑转绿并提交 `feat: 区分直接与待发现工具成本`。

### Task 6: HTTP 验收及回归

- [ ] 在任务 4 接线前先写 `agent/ToolSearchWireTest.java`，参考 `SkillToggleWirePropagationTest.java` 的本地 HTTP 夹具；用 JSON 解析请求，断言首包和新回合无目标、第二包目标恰一次、内置保留、hidden 从未出现。`check 'ToolSearchWireTest'` 在未接线时应红。
- [ ] 接线后 `check 'ToolSearchWireTest,ToolSearch*Test,Mcp*Test,CodingAgentContextTest,ContextUsageTest'` 转绿。失败则定位实际请求与执行快照的差异，不弱化断言。
- [ ] 运行下方回归，核对退出码、失败和跳过数。独立审查分支，记录证据与限制到 `springai-code-tui/ROADMAP.md`，提交 `test: 验证按需工具在实际请求中的可见性`。不合并、不发布。

```bash
env -u DEEPSEEK_API_KEY -u BRAVE_API_KEY -u ZHIPU_API_KEY -u BOCHA_API_KEY -u DASHSCOPE_API_KEY -u OPENAI_API_KEY -u ANTHROPIC_API_KEY -u CODETUI_MCP_SMOKE_URL mvn -pl springai-code-tui -am test
```
