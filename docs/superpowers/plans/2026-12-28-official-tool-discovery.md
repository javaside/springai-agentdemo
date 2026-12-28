# P0.2.1 官方循环首批离线对照 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 将临时实验变为可重复的工具循环及真实记忆回归，不更换生产默认值。

**Architecture:** 用真实 ChatClient 和脚本模型观察每次请求。A 复用现有 ToolSearchLoopTest，B 官方原生，C 仅改变索引文本，D 扩展官方每轮准备逻辑；测试依赖不进入发行包。

**Tech Stack:** Java 17，Spring AI 2.1.1，Lucene 9.12.3，JUnit 5。

**Spec:** [设计](../specs/2026-12-28-official-tool-discovery-design.md)

## Global Constraints

不启用远程 Embedding，不做中文同义词或翻译，不改变生产配置。测试包路径 `springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/mcp/`。不提交试用版本改动。

## Review Focus

同批猜名不得提前执行；同批错误不得吞掉有效命中；历史不可扩大当前授权；完整注册名与短名分离；阻塞和流式均保留实际返回消息和调用 ID。

### Task 1: 固定原生对照和候选扩展

- [ ] `springai-code-tui/pom.xml` 增加 test 作用域官方 advisor、tool 和 lucene-core。在 `OfficialDiscoveryTest.java` 用同一脚本断言首轮可见性、搜索后目标可见、调用计数 0→1；同批未知工具后原生转换异常与候选继续。无关键词描述对照标准化前后结果。
- [ ] 执行定向命令，确认未扩展时不能常驻或恢复。`DiscoveryCandidate.java` 用官方父类选择结果，只给父类提供校验后的引用视图；原始消息返回模型。按单条响应拒绝非字符串数组、损坏 JSON 和纯文本，保留合法引用。
- [ ] 加真实 SessionMemoryAdvisor 多回合、撤权、同名和不同索引范围断言；观察实际历史，不能用手工回填冒充自动恢复。
- [ ] 定向及完整离线回归通过后提交 `test: 对照官方工具发现循环和历史授权边界`，记录证据。

```bash
mvn -pl springai-code-tui -am test -Dtest='OfficialDiscoveryTest,ToolSearch*Test' -Dsurefire.failIfNoSpecifiedTests=false
env -u DEEPSEEK_API_KEY -u BRAVE_API_KEY -u ZHIPU_API_KEY -u BOCHA_API_KEY -u DASHSCOPE_API_KEY -u OPENAI_API_KEY -u ANTHROPIC_API_KEY -u CODETUI_MCP_SMOKE_URL mvn -pl springai-code-tui -am test
```

首批不构成生产切换验收；HTTP、真实任务、后台审批、重载、压缩与分叉依设计另行验证。

### Task 2: 官方候选 HTTP 和权限接线

- [ ] 新增 `OfficialDiscoveryWireTest.java`：本地 SSE 提供 search → target → stop 脚本，核对真实请求的工具名、结果和调用计数。覆盖放行、后台 ASK、搜索 deny、PreToolUse 拦截；后一对断言目标定义从未出现。
- [ ] `mvn -pl springai-code-tui -am test -Dtest='OfficialDiscovery*Test,ToolSearch*Test' -Dsurefire.failIfNoSpecifiedTests=false` 确认未装饰的官方搜索未遵守本地规则。
- [ ] 在 `DiscoveryCandidate.Factory` 注入 `UnaryOperator<ToolCallback>`；模型和官方引用解析仍用 toolSearchTool，审批与事件沿用项目名 ToolSearch。目标使用原 MCP 装饰器，后台上下文透传。
- [ ] 复跑定向及上方全量离线命令，审查后提交。仍仅限测试，不以单一 provider 的模拟结果作为上线依据。

### Task 3: 并发派发与生命周期

- [ ] `OfficialDiscoveryScopeTest.java` 以同一个 ChatClient、父会话和共享 Lucene 索引，屏障控制 A 建索引后 B 建索引再放行 A，两个真实搜索响应分别只能包含自己的完整名。先用 Task 2 定向命令确认红灯。
- [ ] `DiscoveryCandidate.java` 用官方的 sessionIdKeyName 分离记忆键和派发键。旧夹具沿用会话键，独立派发必须显式提供键；并行两路分别走 call 和 stream。验证正常、异常退出均按派发回收，不影响另一派发。
- [ ] 对固定作用域依次重用同一清单、替换工具、清理重建；断言实际结果和索引重建次数。只用内存回调，不启动 MCP。复跑定向与离线全量，记录实验边界。

### Task 4: 真实会话文件、分叉与压缩

- [ ] 新增 `OfficialDiscoverySessionTest.java`，用 `@TempDir` 和项目 FileSessionRepository 写入真实搜索结果，重开仓库并分叉。验证分叉只有新授权工具，父会话不被改写。
- [ ] 复用 `OfficialDiscoveryTest.Script`；先确认原内存夹具不能跨实例恢复，再改为可注入 SessionService。使用项目有界压缩策略和固定摘要，验证包含旧注册名的摘要不产生授权，压缩后可重新发现。
- [ ] 同步、流式都跑 Task 2 的定向命令及离线回归。测试不用真实模型，不更改用户会话。

### Task 5: 生产 opt-in

- [ ] 参数化 `ToolSearchWireTest` 验证 legacy 与 lucene 首包、工具发现和下一回合；验证阻塞子任务、无候选和旧权限规则。先跑 Task 2 定向命令，确认官方入口缺失。
- [ ] 将三项依赖转为编译范围。`McpRegistry` 在启动时选择策略，`ToolSearch` 提供派发快照和装饰器；`McpDiscoveryAdvisor` 基于官方初始化与每轮选择，`AgentTools`、`SubagentRunner` 注入，`CodingAgent` 计量实际定义。仅选择 lucene 的路径改变。
- [ ] 定向及离线全量回归、审查、验证 dist 实际包含依赖、更新 MCP 指南和路线图后提交。无真实模型数据不切默认。

### Task 6: 按用户要求结束双轨试用

- [ ] 不配置策略直接运行 ToolSearchWireTest，确认原入口测试失败。删除开关、旧检索器、DiscoveryChatModel 和执行层补表，主子统一走官方路径，保留权限别名。
- [x] 迁移旧测试，运行定向和离线全量，重建 dist，核实两个包无旧类并在不设置策略时验证生产入口。

### Task 7: P0.2.2 检索质量对照

- [ ] `McpIndexQualityTest.java` 固定三服务 47 个已观测注册名，统一中性描述隔离名称效果；另测同短名、服务限定、多词、空结果。对 RegexToolIndex、LuceneToolIndex 和生产 Names 运行同一查询集，记录 Top 1、Top 5、负例和预热后的检索耗时，不按时间断言。
- [ ] `mvn -pl springai-code-tui -am test -Dtest='McpIndexQualityTest' -Dsurefire.failIfNoSpecifiedTests=false` 验证排名和身份边界；若红，仅对明确误差调整生产检索字段，不添加词典或第二套搜索器。
- [ ] 重跑对照及 Task 1 完整离线命令。记录测试集范围，不能把名称实验当成完整描述或真实任务成功率。
