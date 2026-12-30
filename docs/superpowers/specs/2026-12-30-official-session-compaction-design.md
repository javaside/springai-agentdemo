# code-tui 使用 Spring AI 官方会话压缩

## 目标和证据

自动和手动压缩均由 Spring AI 2.1.1 决定窗口、轮次边界、摘要与结果；继续使用 SessionService 追加日志。不改 demo、不修改现场会话、不重跑历史工具。

事故的脱敏复现结构（零基序号）：1887 USER、1888 ASSISTANT 调用 Bash、1889 COMPACTION（coveredEventCount=1889，pinnedEventIds 和 preservedEventIds 为空）、1890–1891 两条摘要、1892 TOOL 返回同一 ID。原日志成对，活跃消息只有摘要和孤立结果。不能只检查原始日志，也不能从记录反推具体运行时预算。测试用合成消息替代私有历史。

在 v1.37.0 发行目录复核：

```bash
p=org.springframework.ai.session.compaction
javap -classpath lib/spring-ai-session-2.1.1.jar -p -c "$p.WindowCompactionStrategy" "$p.TokenCountTrigger" "$p.EventText" "$p.ChatModelSummarizer"
```

实测调用链：WindowCompactionStrategy.compact → rawCut → snapToTurnStart → 到末尾时 lastTurnStart → 切点为零时 unchanged；TokenCountTrigger → EventText.of，含 ToolCall.arguments 和 ToolResponse.responseData。ChatModelSummarizer.builder(ChatModel) 接收模型，摘要调用 ChatModel.call。现有 BoundedSummarizationCompactionStrategy.splitEvents 的超预算分支会清空 kept，另一回退按最后一个事件切分。

## 选择

采用官方完整策略。否决修补自定义切点（重复维护轮次语义）及默认保留自定义摘要器（无需先假定官方不可用）。不得自行重算官方返回的 covered、preserved 或写入边界。

## 接线与行为

- 保留 PreflightCompactionAdvisor 在加载历史前调用 SessionService.compact。自动触发改为 TokenCountTrigger，沿用当前阈值计算和估算器，按请求读取当前模型配置，校验 int 范围。窗口用 WindowCompactionStrategy.tokenBudget，沿用自动窗口预算（现有 targetBudget 的一半，已预留图片清单空间）。
- `/compact` 仍显式触发，官方 lastEvents(20) 对齐轮次，不保证精确条数。两条路径使用 ChatModelSummarizer 和应用的辅助 ChatModel，不接工具循环；使用 eventFormatter 保留工具参数和结果，验证前次摘要、图片引用、进度通知和取消。无可归档轮次时不得报告压缩成功。
- 以官方结果为准，保留应用层 UI、模型选择和媒体引用适配。删除被替代的切分、触发、递归摘要及校准代码前核对其他引用；保留独立用途的 token 统计。同步使用说明和实现索引。
- 官方摘要不能假设能容纳任意长历史。用限制输入的假模型验证超限、空摘要、异常与取消：不写损坏边界、不静默丢历史、不反复提交同一超限请求。无法安全继续时明确提示；如官方单次摘要不能满足原先超长输入能力，先报告差异并另行确认扩展方案，不恢复自定义切点。
- 迁移不会自动修复旧边界。恢复时只对已确认的跨边界孤儿做请求级修复：仅当原日志可唯一匹配完整调用组且结果齐全时恢复对应调用，不改变持久历史、不执行工具；无法安全恢复则阻止无效请求并提示。需验证最终请求与后续回合，禁止全局删除工具结果。

## 时序保护

旧会话首次加载先识别异常边界，修复请求视图前不得让预压缩覆盖现场；对受影响的活跃视图阻止再次自动或手动归档，直到具备安全的归档输入。测试旧会话已过阈值的首次请求。成功通知放到 SessionService.compact 确认持久化后，注入仓库写入失败验证不误报。

## 验收

先以旧实现复现失败，再验证官方策略。覆盖压缩恰在工具调用与结果之间、并行工具、仅一轮且超预算、重复压缩、切换模型、手动压缩、旧边界恢复和摘要失败。验证 SessionService 重载后的活跃视图与实际交给假模型的消息顺序及 ID；既断言调用在结果前，也断言结果未被删除。无需真实 API。执行 `mvn -pl springai-code-tui -am test`；不改动用户现有工作树内无关文件。
