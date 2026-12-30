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

## 复核后的执行规则

1. **旧边界**。发行目录运行 `javap -classpath lib/spring-ai-session-2.1.1.jar -p -c org.springframework.ai.session.DefaultSessionService`，compact 在偏移 61 取 EventFilter.active，75 构造 CompactionRequest，83、98 分别调用触发器和策略。仅改出站请求不会修复下次压缩输入。采用同一只读修复视图服务于记忆加载、触发和策略：在活动事件读取层，对可唯一还原的一组结果，在首条结果前插入原始调用事件（沿用原 ID，去重，检查顺序及完整性），全量日志读取不变。每次重载都从原日志与最新边界重算，禁止缓存旧视图。修复后经校验即可压缩，不需等待另一次用户操作。若新边界已覆盖该组或正常保留它则不再补入。先用真实 DefaultSessionService 和临时仓库验证活动读取路径、ID 可引用、再次压缩和重启；不能实现时阻断该异常会话的归档并报告，不伪造边界。不可还原的组不发送、不归档，提示开新会话。只测副本，绝不改事故现场。
2. **主请求放行**。触发阈值是提前整理历史的水位，不是模型输入上限。无可切轮次、摘要失败或压缩后仍过大时，在最终模型入口对完整请求（系统提示、历史、当前消息、工具定义、媒体和输出预留）按当前模型配置估算；配对合法且估算不超过上下文窗口才放行，否则停止并提示原因。估算不是服务端保证，服务端明确超限不原样重试。取消、持久化状态不明或消息非法时直接停止。手动压缩不发主请求，区分无须压缩和失败。
3. **重复超限**。同一进程内自动和手动共用有界失败记录（会话、提供方、模型、容量和实际摘要输入指纹，最多 128 条，淘汰后允许重试，不记录明文）。在辅助模型调用层识别确定的上下文超限，不能从 unchanged 猜测。相同输入命中则跳过模型调用并提示，输入或模型配置变化可重新尝试；重启不持久化，瞬时错误和取消不记入。验证调用次数，不把不同轮次的新输入误判为重复。

### 主请求边界与拒绝后的会话

范围限定为 code-tui 主会话的每次主模型调用，包括未触发压缩的首轮和工具续轮；不涉及子代理、辅助服务或跨进程共享写入。并发验收限同进程同仓库实例。下述拒绝输入排除保证仅适用于写入前阻断或安全撤回成功；版本冲突时数据保护优先，停止当前请求，明确告知残留输入可能在后续或恢复时被合并，建议改用新会话，不新增持久隔离机制。

- 首次请求只指原始用户提交，不含 CodingAgent.prepareResume 的 FROM_TEXT 或 FROM_TOOLS。自动续跑超限即停止续跑，保留此前历史，不撤回重建的消息，不重复追加续跑提示。请求在途新增的插话不属于撤回对象；已落盘的保持原样，尚未落盘且未送达的独立返回待发区供用户确认，不与被拒正文拼接或自动重放。验证两种续跑和在途插话均不丢失、不重复。
- 输出预留是应用估算规则，不是官方默认值。取最终合并后正数输出上限；未设置时预留 `min(8192, ceil(窗口 / 10))` tokens，不修改发送参数。输入估算加预留等于窗口时允许，多 1 则拒绝。按回合冻结的模型计算，不用摘要专用的 maxTokens。验证显式值和缺省值两条路径。
- CodingAgent.java:655、1094 的 foldTrailingUserIntoOutbound 会把残留 USER 拼进下一轮。对首次主请求在本地预算检查被拒，或已发送但服务端在任何输出和工具调用前明确以输入超限拒绝的情况，执行同一撤回与恢复规则，两者都要测重启和并发；网络中断、错误含义不明或已有输出不触发撤回，沿用原错误处理。被明确拒绝的输入保留在 UI 供编辑，不进入后续模型历史。优先在写入前完成校验；必须在写入后才能判定时，仅在会话 ID、版本和本轮新增尾事件 ID 全部匹配时撤回本次新增 USER，恢复本轮折叠前原有的待发内容，保留已有合法压缩，不得回滚整份快照。发生并发冲突时停止并明确提示，禁止误删他人事件。已执行工具的续轮绝不按新输入撤回，保留完整调用组，提示先整理上下文。测试拒绝长输入后改发短消息、重启后发送、预存插话、工具续轮及并发写入。

### 官方摘要实测（离线合成，不代表真实服务容量）

在发行目录以 `jshell --class-path 'lib/*'` 执行：

```java
import org.springframework.ai.session.*;
import org.springframework.ai.session.compaction.*;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.model.*;
var s=Session.builder().id("test").build();
SessionEvent u(String x){return SessionEvent.builder().sessionId("test").message(new UserMessage(x)).build();}
var n=new java.util.concurrent.atomic.AtomicInteger();
ChatModel m=p->{n.incrementAndGet();System.out.println("length="+p.getContents().length());throw new IllegalArgumentException("context_length_exceeded");};
var w=WindowCompactionStrategy.builder().tokenBudget(1).summarizer(ChatModelSummarizer.builder(m).onSummarizationFailure(r->System.out.println("failure")).build()).build();
var a=u("a".repeat(20000));
var b=u("b".repeat(20000));
var q=CompactionRequest.of(s,List.of(a,b,u("end")));
for(var r:List.of(CompactionRequest.of(s,List.of(a)),q,q))System.out.println("unchanged="+w.compact(r).isUnchanged()+" calls="+n.get());
```

单轮 unchanged、调用 0 次；随后两次各发一个 40792 字符的请求，各触发失败回调并返回 unchanged，累计调用 1、2 次。说明窗口预算不限制摘要请求大小，官方不会跨调用去重，也不是一次压缩内部死循环。原事故的 tokensEstimatedSaved 不是实际摘要输入长度。官方单次摘要超限不自动递归；本设计默认安全停止或按上述规则放行主请求，不承诺自动消化任意超长历史。若验收要求恢复分块能力，单独批准后再扩展。

## 验收

先以旧实现复现失败，再验证官方策略。覆盖压缩恰在工具调用与结果之间、并行工具、仅一轮且超预算、重复压缩、切换模型、手动压缩、旧边界恢复和摘要失败。验证 SessionService 重载后的活跃视图与实际交给假模型的消息顺序及 ID；既断言调用在结果前，也断言结果未被删除。无需真实 API。执行 `mvn -pl springai-code-tui -am test`；不改动用户现有工作树内无关文件。
