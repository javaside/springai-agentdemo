# code-tui 接入 `conversation_search` 实施计划

> **For agentic workers:** 按 TDD 逐任务执行：先写失败测试 → 看它红 → 最小实现 → 绿 → 提交。

**Goal:** 把官方 `SessionRecallTools`（`conversation_search`）接进 code-tui 主 agent：主 agent 可见可调、子 agent 不可见、
权限层恒放行、`submit` 的 toolContext 带 session id，使模型能把被压缩覆盖的原文搜回来。顺手修正两处过时文档。

**Architecture:** 存储层零改动。三处接线：`AgentTools.build` 装配并装饰工具（仅主 agent）、`ToolRegistry` 登记 INTERNAL、
`CodingAgent.submit` 的 toolContext 补 `SESSION_ID_CONTEXT_KEY`。端到端测试走真装配（`AgentTools.build` →
`RuntimeToolSet.toolsOf` 取出装饰后的 `conversation_search` → 真 `SessionService` + `FileSessionRepository` 压缩后召回）。

**Tech Stack:** Java 17、Spring AI 2.1.0（`spring-ai-session`）、JUnit 5、Maven。

**Spec:** `docs/superpowers/specs/2026-12-16-code-tui-session-recall-design.md`

## Global Constraints

- 语言级别 17（`maven.compiler.release=17`）。
- 测试命令带模块作用域与 `-am`；单类加 `-Dsurefire.failIfNoSpecifiedTests=false`；禁止整仓 `mvn test`。
- 分支 `feature/session-recall-tool`，不直接提交 `main`。
- 提交信息 `type: 说明`（`feat:` / `test:` / `docs:`），正文中文；功能与测试同一提交。
- 不改 `FileSessionRepository` / 落盘格式 / 压缩策略 / `springai-agent-demo`。
- 每个红测试必须真看到红，且红的原因是「功能缺失」而非笔误。

## Task 1：主 agent 挂 `conversation_search`，子 agent 不挂，权限层 INTERNAL

- [x] 新建 `springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/AgentSessionRecallToolTest.java`
      （照 `AgentMemoryToolsTest` 的 `dummyRegistry()` + `AgentTools.build` 写法），四个用例：
  - `mainAgentToolSet_containsConversationSearch`：`RuntimeToolSet.toolsOf(rt)` 含 `conversation_search`。
  - `subagentToolSet_excludesConversationSearch`：`rt.subagentRunner().toolNamesForTest()` 不含它；防空转断言含 `TodoWrite`。
  - `conversationSearchIsInternalInRegistry`：`ToolRegistry.lookup("conversation_search").category() == INTERNAL`，
    `targetField == null`。
  - `conversationSearchIsWrappedLikeOtherMainAgentTools`：取出的是 `PermissionCallback`（两层装饰，与 TaskOutput 同构）。
- [x] 跑该类：**红**（`toolsOf` 不含 / `lookup` 返 UNKNOWN / NPE）。
- [x] 最小实现：
  - `AgentTools.build`：把 `sessionService` 构造块前移到工具装配之前；`SessionRecallTools.builder(sessionService).build()`
    → `ToolCallbacks.from(...)` → `PermissionCallback(new ToolEventCallback(callback, listener, todoReminder, hooks), permissionEngine, listener)`
    → `toolsWithTask` 长度 `+5` 改 `+6`，既有五个下标各减一，新下标 `[length - 6]`。
  - `ToolRegistry` 静态块：`put("conversation_search", INTERNAL, null, false)` 附一句为什么。
- [x] 跑该类 + `ToolRegistryCompletenessTest` + `ToolRegistryTest` + `AgentMemoryToolsTest` + `AgentToolsBackgroundWiringTest`：**绿**。
- [x] 提交 `feat: 主 agent 接入官方会话召回工具 conversation_search（子 agent 不挂，权限层 INTERNAL）`。

## Task 2：`submit` 的 toolContext 带 session id

- [x] `PermissionWiringTest` 加用例 `submitCarriesSessionIdContextKeyForRecall`：照 `submitCarriesTurnIdInToolContext`
      用 `CapturingModel` 抓 Prompt，断言 `((ToolCallingChatOptions) options).getToolContext().get("chat_memory_conversation_id")`
      `equals("sid")`（用 `SessionRecallTools.SESSION_ID_CONTEXT_KEY` 常量取键，不写字面量）。
- [x] 跑：**红**（key 不在 toolContext）。
- [x] 最小实现：`CodingAgent.submit` 的 `.toolContext(Map.of(...))` 加 `SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY, sidSnapshot`，
      注释写明「与下方 advisors param 同键同值；SessionRecallTools 从 ToolContext 读，advisor 不写它」。
- [x] 跑 `PermissionWiringTest`：**绿**。
- [x] 提交 `feat: CodingAgent.submit 把 session id 放进 toolContext（conversation_search 的读位）`。

## Task 3：端到端——压缩后被覆盖的事件可被召回

- [x] `AgentSessionRecallToolTest` 加用例 `recallFindsEventCoveredByCompaction`：
  `AgentTools.build` → `rt.sessionService().create(CreateSessionRequest.builder().id(sid).build())` → 追加 4 条 user
  （含独特词 `zqx-recall-probe`）→ `rt.sessionService().compact(sid, r -> true, 策略：前 2 条 covered、后 2 条 preserved、
  summary=[Assistant("summary")])` → 断言 `EventFilter.active()` 不含 probe → 从 `toolsOf(rt)` 取 `conversation_search`
  装饰后的 `ToolCallback`，`call("{\"query\":\"ZQX-RECALL-PROBE\",\"match\":\"any\"}"（入参名按 MethodParameters 实测：query / match / page）, new ToolContext(Map.of(SESSION_ID_CONTEXT_KEY, sid)))`
  → 断言返回文本含 probe 且含 `type`（JSON 结果）。
- [x] 跑：Task 1 完成后应**直接绿**——这是守卫测试（钉住「装饰链 → 真 SessionService → FileSessionRepository →
      边界投影 → EventQuery」整条链在 code-tui 仓库上成立），不是 TDD 红绿循环的一环；在提交信息里如实说明。
      若红，说明装配/装饰/权限层某处坏了，先修再提交。
- [x] 提交 `test: 端到端守卫——装配出的 conversation_search 能召回被压缩覆盖的事件`。

## Task 4：全量测试

- [x] `mvn -pl springai-code-tui -am test`：全绿。已知 flaky `CodingAgentSpikeTest.todoTurnIdBinding` 需真机 key，门控跳过。

## Task 5：修正过时文档

- [x] `AgentTools.java:118-122`「为何不挂 conversation_search 工具」改为「为何现在挂了」：append-only 已落地、
      局限（只搜消息 text、子串匹配）、子 agent 不挂的理由。
- [x] `implementation-map.md`：§6.2「回写形状」段改为「经 `appendEvents` CAS 追加 boundary + synthetic 摘要，被覆盖事件
      留在日志（`EventFilter.all()` 可读，`conversation_search` 可召回）」；§8.1 工具表加 `conversation_search` 行
      （来源 `SessionRecallTools` 官方，**仅主 agent**，权限 INTERNAL）；速查表可加一行「会话召回 / `conversation_search`」。
- [x] `git status` 确认工作树干净后提交 `docs: 压缩改为 append-only 后的文档同步——implementation-map §6.2/§8.1 与 AgentTools 注释`。

## 完成后

- [x] 回到 `main`，`git merge --no-ff feature/session-recall-tool`。
