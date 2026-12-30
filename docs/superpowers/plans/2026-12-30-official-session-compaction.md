# Spring AI 官方会话压缩 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让自动和手动压缩使用官方窗口与摘要，并防止工具调用在跨边界后失配。

**Architecture:** FileSessionRepository 提供一致的活跃视图，DefaultSessionService 负责持久化；按请求创建官方触发器与策略。应用只适配媒体、失败通知、容量检查及拒绝后的恢复，不重算窗口或拼装新边界。

**Tech Stack:** Java 17、Spring AI 2.1.1、Maven 3.9+、JUnit 5、Reactor。

**Spec:** [已确认设计及离线证据](../specs/2026-12-30-official-session-compaction-design.md)

## Global Constraints

- 分支 `feature/official-session-compaction`；不改 demo、现场文件或其他未提交内容。源路径相对 `springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/`，测试相对对应的 `src/test/java` 包；无扩展名的类名均指 `.java`。
- 所有测试使用合成数据、临时仓库和假模型。预期日志用 `ExpectedLog` 接管并断言；不外发真实会话，不依赖密钥。保留全日志、图片引用与工具结果，不重跑工具。
- 以下在仓库根目录定义函数，红绿两次使用同一命令；红必须为预期行为断言失败，不接受编译错误或零测试。绿要求目标用例实际执行、零失败及 BUILD SUCCESS。每次仅暂存该任务的文件，`git diff --cached --check` 后按所列中文消息提交。

```bash
check() { mvn -pl springai-code-tui -am test "-Dtest=$1" -Dsurefire.failIfNoSpecifiedTests=false; }
```

## 每个任务必须同时覆盖的装配与回归点

- 1–5 的首个红测只能经现存入口（旧策略、仓库 findEvents、服务 compact、已装配 ChatModel、CodingAgent）触发；新类型的单测待接口可编译再追加。任务 1 同步替换 PreflightCompactionAdvisor:24–55 的字段、两个构造器和测试调用方。先验证事故形状，再验证替换后的工厂。
- 任务 3 必改 `session/FileSessionRepository:142-193,331-346`，为压缩追加及版本化撤回设置严格写入路径，写失败抛错、compute 不发布新内存版本，避免改变普通非关键写语义。新增 `session/StrictSessionWriteTest` 注入不可写临时目标，断言磁盘重载与内存版本均不变。同步迁移 `AgentToolsCompactionWiringTest` 和 `CodingAgentCompactTest` 的直接引用与通知断言（策略返回 0 次、写入成功 1 次）。任务 3 红绿命令以 `check 'SummaryAttemptGuardTest,NotifyingCompactionStrategyTest,PreflightCompactionAdvisorTest,AgentToolsCompactionWiringTest,CodingAgentCompactTest,StrictSessionWriteTest'` 为准。
- 任务 4 同步修改 `AgentToolsRetryWiringTest:144-224`，先验 Vision → Budget，再验 L1 各模式下 Retry 或原实例；红绿用 `check 'RequestBudgetChatModelTest,AgentToolsCompactionWiringTest,AgentToolsRetryWiringTest'`。
- 任务 5 修改 `AgentTools:779` 的 SessionMemoryAdvisor 接线及 `session/FileSessionRepository`：通过同会话、同回合唯一令牌关联追加，仓库写入成功时捕获真实 USER ID 与提交版本，禁止用最后一条记录猜测，禁止用跨线程 ThreadLocal。折叠前也须 CAS，写入失败或无法唯一关联时不撤回并提示。追加和撤回故障覆盖 `StrictSessionWriteTest`，与任务 5 命令一同执行。
- 任务 6 清理 `AgentTools:188-195` 的 modelSnapshot 和旧类型 import、`compaction/package-info.java`。删除旧类后第一次绿用 clean test 避免旧字节码；副本验收仅用显式指定的临时路径运行 `ActiveToolRepairTest` 的离线测试，不将私有材料加入常规测试。

## Review Focus

- 极小预算和未返回工具结果同时出现，最后一轮不可被归档（1）。
- 同一 ID 在多个旧轮次复用，不得补错调用（2）。
- 自动和手动交替，失败去重不得掩盖模型切换（3）。
- 视觉兑现后刚好多 1 token，首轮与工具续轮都应在发送前发现（4）。
- 超限拒绝与插话、自动续跑交错，不吞输入或重复执行（5）。

---

### Task 1: 官方窗口和摘要，先复现事故

**Files:** 修改 `AgentTools:753-782`、`compaction/PreflightCompactionAdvisor:47-55`、`CodingAgent:1663`、`media/MediaReferencePreservingCompactionStrategy`；新增 `compaction/OfficialCompaction`；测试 `AgentToolsCompactionWiringTest`、`compaction/PreflightCompactionAdvisorTest`、`compaction/BoundedSummarizationSplitBoundaryTest`、`media/MediaReferencePreservingCompactionStrategyTest`。

**Interfaces:** 输入当前模型、估算器和动态预算，产出 `OfficialCompaction.auto(long targetBudget, ChatModel model, TokenCountEstimator estimator)` 和 `manual(ChatModel model, TokenCountEstimator estimator)`，均返回 `CompactionStrategy`；`trigger(long threshold, TokenCountEstimator estimator)` 返回 `CompactionTrigger`。

- [ ] 1. `keepsPendingBashAcrossPreflight`：真实临时文件仓库写旧轮和最新 USER、ASSISTANT(Bash,id=x)，让最新轮大于保留预算；先预压缩再追加结果。断言 `assertTrue(result.preservedEvents().contains(call))`、重载后 `assertEquals(List.of("call:x","result:x"), toolOrder)`，并检查最终假模型收到的顺序。增加并行调用、单轮超预算 `assertTrue(result.isUnchanged())`、连续压缩、手动 20 条跨轮和触发器仅靠工具参数或返回值过阈值的用例。
- [ ] 2. `check 'AgentToolsCompactionWiringTest,PreflightCompactionAdvisorTest,BoundedSummarizationSplitBoundaryTest,MediaReferencePreservingCompactionStrategyTest'`，确认旧策略丢调用。
- [ ] 3. 通过 `SessionService.compact` 接官方 `TokenCountTrigger` 和 `WindowCompactionStrategy`；自动 `tokenBudget(max(1,targetBudget/2))`，沿用原媒体预留，不重复扣除，整数范围检查；手动强制触发 `lastEvents(20)`。每次取当前配置。`ChatModelSummarizer.builder(auxChatModel(registry))` 配置原摘要输出限制和事件格式，假模型断言参数、结果、前次摘要均存在；图片清单只增强摘要，不能改变事件集合。验证无工具回流、切换模型、取消与空摘要。不删尚有引用的旧类。
- [ ] 4. 重跑步骤 2，检查非空归档、原始调用 ID、结果数量和图片路径；极长输入不得默默恢复旧切点。
- [ ] 5. 提交 `fix: 使用 Spring AI 官方压缩窗口保护工具调用轮次`。

### Task 2: 旧边界只读恢复

**Files:** 修改 `session/FileSessionRepository:203-213`；新增 `session/ActiveToolRepair` 和测试 `session/ActiveToolRepairTest`。

**Interfaces:** `static List<SessionEvent> repair(List<SessionEvent> log, List<SessionEvent> active)`；传入同一版本全日志和 `EventFilter.active().apply(log)`，不依赖任务 1 内部切点。

- [ ] 1. `repairsBeforeNextCompaction` 用固定旧边界、两条摘要和结果构造损坏日志，不能用新策略生成故障。断言 `assertEquals(List.of("call:x","result:x"), toolOrder)`、`assertEquals(original, allAfterRead)`；首次即过阈值，真实服务再次归档并重启后不重复。覆盖已正常保留、多个同 ID、并行缺结果、纯读取版本不变。
- [ ] 2. `check ActiveToolRepairTest`，先看到活动视图只有结果。
- [ ] 3. 只在 `filter.activeView()` 时在消息类型过滤和窗口截断之前修复。按最近边界核实完整调用组与结果唯一对应，原事件只补一次，后续按原过滤器非活跃条件过滤，避免二次应用边界。无法还原时阻断自动、手动和出站并提示新会话。验证官方服务写回时引用原 ID 可重载；若不成立停止迁移并报告，不伪造边界。
- [ ] 4. 重跑步骤 2，断言重启、全日志搜索、窗口过滤及无副作用。
- [ ] 5. 提交 `fix: 在记忆加载和再次压缩前恢复旧边界的工具配对`。

### Task 3: 摘要超限与通知时序

**Files:** 新增 `compaction/SummaryAttemptGuard`、`compaction/SummaryAttemptGuardTest`；修改 `compaction/OfficialCompaction`、`compaction/PreflightCompactionAdvisor`、`compaction/NotifyingCompactionStrategy`、`CodingAgent`、`AgentTools`，迁移 `compaction/NotifyingCompactionStrategyTest`。

**Interfaces:** 任务 1 的 `model` 参数使用 `SummaryAttemptGuard.wrap(String sessionId, String provider, String modelId, long capacity, ChatModel delegate)` 返回的 `ChatModel`；自动和手动共享实例，仅用于摘要。

- [ ] 1. `sharedOverflowSkipsIdenticalPrompt` 用设计中的假模型重复拒绝，断言 `assertEquals(1, calls.get())`；改变模型、输入、容量或淘汰后可重试，瞬时错误不缓存。`failedWriteNeverNotifiesSuccess` 断言 `assertEquals(0, successes.get())`，含 unchanged、取消、写盘失败。
- [ ] 2. `check 'SummaryAttemptGuardTest,NotifyingCompactionStrategyTest,PreflightCompactionAdvisorTest,AgentToolsCompactionWiringTest,CodingAgentCompactTest,StrictSessionWriteTest'`，看到第二次调用或提前成功通知。
- [ ] 3. 在调用层以 `SummarizerOverflow` 判定明确超限；进程内线程安全的 128 条有界记录，键含会话、提供方、模型、容量、配置和实际输入指纹，禁止明文。用每次调用独立状态区分空摘要、失败和不需压缩，取消不吞。成功仅由两个入口在服务返回非 unchanged 后通知；验证真实仓库写失败能传播，否则先修复传播路径。
- [ ] 4. 重跑步骤 2，断言不会重复发送、不会误报成功，`ExpectedLog` 验证失败记录。
- [ ] 5. 提交 `fix: 限制相同超限摘要重试并在持久化后通知`。

### Task 4: 主模型入口放行条件

**Files:** 新增 `llm/RequestBudgetChatModel`、`llm/RequestBudgetChatModelTest`；修改 `AgentTools:844-855`、`AgentToolsCompactionWiringTest`。

**Interfaces:** `RequestBudgetChatModel.wrap(ChatModel delegate, ToLongFunction<Prompt> inputTokens, ToLongFunction<Prompt> window)` 返回 `ChatModel`，超限发出专用 `RequestBudgetChatModel.Rejected` 异常，必要参数取回合冻结的提供方和最终选项。

- [ ] 1. `limitsAfterVisionEvenWithoutCompaction`：窗口 10000，缺省预留 1000，9000 放行、9001 拒绝，`assertEquals(1, sent.get())`。覆盖显式预留、8192 上限、图片和工具定义、非法配对、单轮 unchanged、摘要失败、取消及写入状态未知。
- [ ] 2. `check 'RequestBudgetChatModelTest,AgentToolsCompactionWiringTest,AgentToolsRetryWiringTest'`，确认旧链发送超限输入。
- [ ] 3. 仅主链置于 Vision 内、RetryStream 外；同步、流式均校验系统消息、历史、当前消息、工具参数和结果、定义及媒体，预留正数输出上限或 `min(8192,ceil(window/10))`。估算不溢出，合法且总量不大于窗口才发送；取消、状态不明直接停止。保持辅助和子代理装配不变。
- [ ] 4. 重跑步骤 2，确认首轮、续轮及切换提供方时的发送次数。
- [ ] 5. 提交 `fix: 按最终主请求预算决定压缩后是否放行`。

### Task 5: 被拒输入与续跑

**Files:** 修改 `CodingAgent:651-705,831,1094`、`../ui/CodeTuiView`；测试 `CodingAgentTurnResumeTest`、`InterjectionHistoryTest`，新增 `RejectedInputTest`。

**Interfaces:** 消费任务 4 的 `Rejected` 或服务端首次输出前明确输入超限；新增 `CodingAgent` 内部 `RejectedTurn(String sessionId, long version, String appendedId, List<SessionEvent> pending)`，`boolean restoreRejected(RejectedTurn turn)` 使用仓库 `replaceEvents` 版本校验。

- [ ] 1. `shortInputAfterRejection` 对本地和远程拒绝重启后断言 `assertEquals("短消息", nextText)`；`resumeNeverRollsBack` 对 FROM_TEXT、FROM_TOOLS 断言 `assertEquals(0, withdrawals.get())`。覆盖预存插话、在途插话、部分输出、网络错误和并发版本冲突。
- [ ] 2. `check 'RejectedInputTest,CodingAgentTurnResumeTest,InterjectionHistoryTest'`，复现尾部 USER 污染下一轮。
- [ ] 3. 首次提交折叠前记录待发内容，追加时绑定实际事件 ID 和版本，拒绝只撤回匹配尾事件并恢复原待发内容，不覆盖压缩。冲突停止并提示残留风险；正文返编辑区，未送达且未落盘插话独立待发，已落盘的不动。续跑超限停止且不撤回、不重放；其他错误保持原语义。
- [ ] 4. 重跑步骤 2，验证短消息、历史、UI 与工具执行次数。
- [ ] 5. 提交 `fix: 避免被拒输入污染后续会话及续跑`。

### Task 6: 移除旧路径与验收

**Files:** 清理 `compaction/{BoundedSummarizationCompactionStrategy,CalibrationState,CompleteTokenCountTrigger}` 及 `AgentTools` 遗留接线；迁移 `compaction/{BoundedSummarizationCalibrationTest,CalibrationStateTest,ContextStatsTest,BoundedSummarizationSplitBoundaryTest}`、`mcp/OfficialDiscoverySessionTest`；更新 `springai-code-tui/README.md`、`springai-code-tui/docs/implementation-map.md`。

**Interfaces:** 仅依赖任务 1–5 公共行为，保留独立 token 统计和工具发现契约。

- [ ] 1. 在 `AgentToolsCompactionWiringTest` 增加 `noLegacyStrategy`，对三个旧类用 `assertThrows(ClassNotFoundException.class, () -> Class.forName(fqn))`；迁移旧测试的有效行为，不再断言废弃的校准实现。
- [ ] 2. `check AgentToolsCompactionWiringTest`，确认旧类仍在。
- [ ] 3. 检索全部引用后删除旧类及仅服务旧策略的辅助代码。同步文档，说明单次摘要容量、无可压缩轮次、旧边界和失败提示。
- [ ] 4. `mvn -pl springai-code-tui -am clean test` 后 `mvn -pl springai-code-tui -am test`，检查每模块报告、零失败及 BUILD SUCCESS。用事故日志临时副本离线跑任务 2 恢复链，禁止打印正文、提交副本或访问真实模型；核对原件不变、重载后工具配对、后续短消息成功。若无副本权限，明确报告未验。对照设计做全分支审查，修复后重跑受影响用例及全量测试。
- [ ] 5. 提交 `refactor: 移除自定义压缩路径并同步使用说明`。不自动合并、推送或发布。
