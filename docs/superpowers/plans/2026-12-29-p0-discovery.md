# P0 检索与上下文 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 完成 P0.2.3、P0.2.4 和 P0.3。

**Architecture:** 在生产 Names 的授权清单内懒建官方向量索引，主子共享有界文本向量缓存，不共享索引。UI 读最近状态。

**Tech Stack:** Spring AI 2.1.1、Java 17、Maven。

**Spec:** [设计](../specs/2026-12-29-p0-discovery-design.md)

## Global Constraints

无聊天配置继承、无远程实测、无模型下载、无用户数据外发。默认 Lucene。路径相对 code-tui 的 codetui 包。

## Review Focus

跨权限、坏响应、重建、超时与中断、默认上下文丢功能。

### 1. 可选向量和融合
- [ ] `agent/mcp/SemanticSearchTest.java` 用回环服务器验证两协议、零默认流量、缓存、清理、授权、异常和 strict；先跑失败用例。
- [ ] `agent/mcp/SemanticSearch.java` 及 `McpDiscoveryAdvisor.Names` 接入官方索引；McpRegistry 和 SubagentRunner 传递同一配置。复测转绿提交。
### 2. 观察与实测
- [ ] `ui/ContextUsageTest.java` 先断言状态，接 SubmitHandler、CodingAgent、CodeTuiView、ContextUsage。用 `LocalDiscoveryTest` 门控跑本地模型和样本，记录动态结果对照，提交。
### 3. 默认上下文
- [ ] 用真实请求核对重复说明，先断言缺陷再改 `agent/AgentTools.java`，保留行为并比较 token，提交。

```bash
mvn -pl springai-code-tui -am test -Dtest='SemanticSearchTest,ContextUsageTest,ToolSearchWireTest,McpIndexQualityTest' -Dsurefire.failIfNoSpecifiedTests=false
CODETUI_LOCAL_DISCOVERY_TEST=1 mvn -pl springai-code-tui -am test -Dtest=LocalDiscoveryTest -Dsurefire.failIfNoSpecifiedTests=false
```

最后关闭外部模型门控执行 `mvn -pl springai-code-tui -am clean test`，再打 dist。未测项明确记录。
