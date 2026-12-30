/**
 * {@code PreflightCompactionAdvisor} 在加载记忆前触发压缩，{@code OfficialCompaction}
 * 配置 Spring AI 的 token 触发器、整轮窗口和单次摘要器。{@code SummaryAttemptGuard}
 * 避免重复发送已明确超限的摘要请求。压缩是否成功以会话服务完成持久化为准。
 */
package io.github.javaside.springai.codetui.agent.compaction;
