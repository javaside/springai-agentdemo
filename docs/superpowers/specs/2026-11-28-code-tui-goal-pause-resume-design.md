# code-tui /goal 暂停 · 恢复 · 跨会话持久化 设计

- 日期：2026-11-28
- 状态：已批准·已实现（计划：docs/superpowers/plans/2026-11-28-code-tui-goal-pause-resume.md）
- 基线：[2026-09-23-code-tui-goal-design.md](2026-09-23-code-tui-goal-design.md)（下称「原 spec」）。本文**推翻**原 spec 两处决策：§1「持久化：会话内存态，退出即失，不落盘」与 §2「不做 pause/resume 显式命令」；其余（状态机、熔断矩阵、评估器、权限）沿用，冲突以本文为准。
- 参考：原 spec §3.3（Esc 两级）、§5.1（状态机）、§7（熔断矩阵）

## 1. 背景与目标

现状：goal 的暂停只有 Esc 一级，恢复只有「发任意消息」一条路。两个问题：

1. **不可发现**。补全菜单里 `/goal` 只有一条、描述只提 stop；选中裸 `/goal` 而尚未设定目标时只给一行 notice——用户体感是「什么都没有」。
2. **恢复不精确，且不跨进程**。发消息恢复靠用户手写一句「继续」，模型只能凭会话历史回忆目标，自动轮 prompt 里「目标 / 上轮评估结论 / 累积进度账本」三段脚手架全部缺席。更要紧的是 goal 只活在进程内存：退出再 `-c` 回来，目标直接没了（`HistoryReplay.hasGoalTraces` 只能提示「已失效」）。

目标：给 goal 加**真正的暂停与恢复**——暂停把当前状态记下（含落盘），恢复从暂停处接着做；命令面可发现、可 Tab 补全；跨进程 `-c` 回来也能接着跑。Esc 两级语义保留不动。

用户已拍板：

| 决策点 | 结论 |
|---|---|
| 暂停语义 | 真停：取消在飞回合 + PAUSED，与 Esc 第一级同效 |
| 恢复语义 | 从中断处继续：立刻派发自动轮，带完整脚手架，不先评估 |
| 跨会话 | 要：`-c` 恢复会话后 goal 能接着跑 |
| 命令格式 | 连字符：`/goal-pause` `/goal-resume` `/goal-stop`，不用空格子命令 |
| 持久化位置 | Session metadata |

## 2. 范围

**做**：`/goal-pause` / `/goal-resume` / `/goal-stop` 三条命令（进补全菜单）；裸 `/goal` 改多行输出；`PauseReason` 增 `COMMAND` / `RESTORED`；goal 快照落 Session metadata；`-c` / `/resume` / `/fork` 恢复为 `PAUSED(RESTORED)`；`/clear` 不污染新会话；文档同步。

**不做**：交互式 goal 面板（裸 `/goal` 开面板按键操作——等命令用顺了再评估）；headless `-p` 模式接 goal；`/goal amend`；goal 状态事件流落盘（只存最新快照）；打开程序自动续跑。

## 3. 用户可见行为

### 3.1 命令面

| 命令 | 行为 |
|---|---|
| `/goal <条件>` | 不变：设定并立即排首轮 |
| `/goal` | ~~多行进 scrollback（§3.2）~~ → **2026-12-02 变更**：照 `/queue` 先例不清输入框、只给一行用法 notice；状态面板移交 `/goal-status`（见本节末「后续变更」） |
| `/goal-status` | **2026-12-02 新增**：多行状态面板进 scrollback（§3.2 原裸 `/goal` 的职责） |
| `/goal-pause` | RUNNING → 取消在飞回合 + `PAUSED(COMMAND)`；其余相位只提示不动 |
| `/goal-resume` | PAUSED(任意原因) → RUNNING，重置熔断计数，**立刻排一个自动轮**；其余相位只提示 |
| `/goal-stop` | 任何非终态 → `CLEARED`，回显被清条件（原 `/goal stop` / `/goal clear` 保留为隐藏别名） |

补全菜单新增三条，紧跟 `/goal` 之后。顺序是硬约束——`/skill` 必须先于 `/skills` 的同一个坑（`CodeTuiView.java:410`）：`/goal` 必须是首个前缀匹配，否则输入 `/goal` 回车会误选 `/goal-pause`：

```
/goal          目标循环：/goal <条件> 设定 · 裸 /goal 查看状态
/goal-pause    暂停目标循环（等同 Esc 一次；/goal-resume 恢复）
/goal-resume   从暂停处恢复目标循环（含重启后恢复的会话）
/goal-stop     停止并清除目标循环
```

`/help` 自然多出三行。别名 `/goal stop` / `/goal clear` 不进菜单，reference.md 留一句「兼容旧写法」。

> **后续变更（2026-12-02，用户实机反馈）**：裸 `/goal` 查状态「太难用」——补全菜单里选中它回车就直接执行了，想打条件得重新来。改为：
> - 状态面板移交新命令 **`/goal-status`**（菜单项，无参数，回车即执行）；§3.2 的「裸 `/goal` 输出」自该日起读作「`/goal-status` 的输出」。
> - 裸 `/goal` 照 `/queue` 先例：**不清输入框**，一行 notice `用法：/goal <条件> — …；状态看 /goal-status`。
> - `SlashCommand` 增 `takesArgs` 标记（`/goal`、`/queue` 为 true）：补全菜单里 **Tab / Enter 一律填 `name + " "`、不提交**——中间那个空格是语法的一部分，不该让人再敲一遍；填完就提交会落到「参数为空」的用法提示，等于白选一次。无参数命令回车行为不变。
> - 菜单顺序硬约束仍成立（`/goal` 须排 `/goal-*` 前），但误选后果从「直接暂停」降为「多打几个字」。
> - 旧别名 `/goal stop` / `/goal clear` 保留。

### 3.2 裸 `/goal` 的输出

全部走 `pushInfo` 进 scrollback，**不再用 notice**：

- INACTIVE（从未设定）：

  ```
  ◎ goal 用法：
    /goal <条件>    设定目标，agent 跨轮自主推进直到评估器判定达成
    /goal           查看状态
    /goal-pause     暂停（等同 Esc 一次）
    /goal-resume    从暂停处恢复
    /goal-stop      停止并清除
  ```

- 非 INACTIVE：现有状态面板原样，末尾按相位追加一行
  - RUNNING：`  可用：/goal-pause · /goal-stop`
  - PAUSED：`  可用：/goal-resume · /goal-stop`
  - 终态：`  可用：/goal <条件> 设定新目标`

### 3.3 暂停：`/goal-pause` 与 Esc 的关系

- `/goal-pause` **复用 Esc 第一级的完整路径**：取消在飞回合、插话回填输入框、清排队消息——区别只在 goal 侧原因记 `COMMAND` 而非 `ESC`，提示换成命令版：`◎ goal 已暂停，/goal-resume 继续 · /goal-stop 放弃`。
- Esc 两级语义**不变**：RUNNING→`PAUSED(ESC)`；`PAUSED(ESC)`→`CANCELLED`。
- Esc 对 `PAUSED(COMMAND)` / `PAUSED(RESTORED)` **不升级**（现有规则「PAUSED 非 ESC 不升级」天然覆盖）：命令面暂停的 goal 只能用 `/goal-stop` 放弃。理由：既然给了显式命令，取消就该显式；否则「/goal-pause 后顺手 Esc 掐回合」会把整个 goal 取消掉。
- 熔断暂停（STALLED / ERROR / EVALUATOR / PROTOCOL）行为不变，但同样可被 `/goal-resume` 恢复。

### 3.4 恢复：`/goal-resume`

- 仅 PAUSED 可用：→ RUNNING，四族熔断计数清零（与「发消息介入」同待遇——用户按了恢复就是介入），`autoTurnPending = true`，无倒计时——下一个空闲批即派发自动轮。敲下去就看到 agent 开始动。
- 自动轮 prompt 用现有 `buildAutoTurnPromptLocked`：`[goal 继续 N/M]` + 目标 + 上轮评估结论 + 累积进度。模型据此 + 会话历史里中断前已完成的工具调用对，从中断处继续。中断点精度 = 最后一个完成的工具调用（正在流式生成的那段 advisor `after()` 未落盘），与进程内 Esc 暂停一致。
- 发消息恢复的旧路径**保留**（`onUserDispatch` 不动），仍是不置 pending 的「用户轮先走」语义——**但 `PAUSED(RESTORED)` 例外**：恢复出的 goal 只认 `/goal-resume`，发普通消息不回 RUNNING（`onUserDispatch` 只推进 dispatchSerial、不清计数）。理由：`-c` 回来后用户随口问一句「先看下 git status」，若算恢复，这轮结束即评估 → 自动轮 → 循环悄悄重启，正是 §4.4 要避免的；§3.5 的提示行也只给了 `/goal-resume` / `/goal-stop` 两个出口。
- 决策点复检照旧：恢复时若轮数已满 → `MAX_TURNS`，预算已超 → `BUDGET_EXCEEDED`（恢复后立刻终态，一行总结）。
- 其余相位只提示：RUNNING → `goal 正在运行`；INACTIVE → `尚未设定 goal：/goal <条件> 设定`；终态 → `goal 已结束（SATISFIED），/goal <条件> 设定新目标`。

### 3.5 跨会话恢复

- 快照落盘（§5.3）。`-c` 启动、`/resume` 面板恢复、`/fork` 分叉后，GoalManager 从目标会话 metadata 读快照：
  - 非终态（RUNNING / PAUSED 不论原因）→ 一律 **`PAUSED(RESTORED)`**。不自动续跑——一打开程序就调工具烧 token 风险太大；恢复时会话历史刚重整、模型上下文刚重建，先让用户看一眼。
  - 终态 → 同终态，`/goal` 可查报告（与「终态后面板保留报告」口径一致）。
  - 无快照 / 解析失败 → INACTIVE（有 goal 痕迹的旧版本会话仍走原「已失效」提示行）。
- `replayHistory` 的提示行改为：
  - 恢复出非终态 goal：`上次会话有未完成的 goal：<条件>（N/M 轮）— 已暂停，/goal-resume 继续 · /goal-stop 放弃`
  - 无快照但有痕迹（旧版本会话）：原 `上次会话有未完成 goal，已失效`
  - 终态：不打印（面板可查）
- 进入 `PAUSED(RESTORED)` **不走** `goalNoticeIfTransitioned` 的变迁总结行（避免与上面那行重复）。
- `/clear`（`switchContext`）：旧会话快照**原样保留**（不清成 CLEARED——它可能正 PAUSED 等着恢复），新会话从 INACTIVE 起步；`/resume` 回旧会话仍能恢复。

### 3.6 状态栏

不变：PAUSED 显示 `◎ goal 已暂停`（原因看面板）。

## 4. 方案选择

### 4.1 命令格式：空格子命令 vs 连字符

- 空格（`/goal pause`）：要在 `handleGoalCommand` 里解析子命令；补全菜单遇空格即关（`typingSlashToken` 只认无空格输入），`/goal p` 补不出 `pause`，子命令在菜单里没位置露脸。
- **连字符（选）**：每条是独立菜单项、带描述；Tab 一路补到底（`/goal-p` → `/goal-pause`）；`/goal-` 即过滤出三条；分发走现有「整行 equals」分支，零解析机制。代价：`COMMANDS` 与 `/help` 各多三行。

### 4.2 暂停语义：软停 vs 硬停

- 软停（让当前轮跑完、不再发下一轮）：Esc 做不到的事，但用户明确要「真的暂停」；且软停若复用 ESC 原因，之后按 Esc 掐在飞回合会被当成第二级 Esc 直接 CANCELLED——是个坑。
- **硬停（选）**：与 Esc 第一级同效，复用同一条取消路径；原因记 `COMMAND`，Esc 不升级。

### 4.3 持久化位置

- 事件流合成 UserMessage（照 `[goal 评估]` 先例）：每次状态变化插一条、CAS 中段插入、所有读历史处都要过滤、且模型会看到它；状态是快照不是事件，还得倒扫。
- 从历史重建（照 todo 面板 `lastTodoSnapshot` 先例）：能从 `[goal 继续 N/M]` 的「目标：」行推出条件和轮次，但暂停原因、熔断计数、已花 token 全丢，被 kill 时只能猜。
- **Session metadata（选）**：`Session.metadata()` 是 `Map<String,Object>`，随 `<sessionId>.json` 持久化（`FileSessionRepository.java:309`），`-c` / `/resume` / `/fork` 天然带上；不在事件流 → 不进模型上下文、不碰 CAS 插入、无需过滤。更新走 `findById → 重建 Session（同 id、换 metadata）→ save`，`save` 保留事件与版本（`FileSessionRepository.java:65`）。代价：fork 会继承快照——恢复成 PAUSED(RESTORED)，想接就 resume、不想要就 stop，可接受。

### 4.4 恢复后行为

- 自动续跑（打开即跑）：最贴近「接着跑」字面，但一打开程序就调工具烧 token，且历史刚重整。
- **落 PAUSED(RESTORED)（选）**：一行提示 + `/goal-resume`，用户看一眼再决定。

### 4.5 裸 `/goal` 的反馈

- 保持 notice：一行小字，用户体感「什么都没有」。
- 交互面板（照 `/tasks` / `/mcp`，按键 pause/resume/stop）：最顺手，但要新写一个面板（百来行），且 pause/resume 已有命令。
- **多行 scrollback（选）**：用法清单 / 状态面板 + 可用操作行，能往上翻，改动集中在 `handleGoalCommand`。

## 5. 状态机变更

### 5.1 PauseReason 增两值

```
COMMAND   用户 /goal-pause（与 ESC 同为用户主动，仅来源不同；Esc 不升级）
RESTORED  跨会话恢复落下的暂停态（仅 restoreFrom 设置）
```

熔断优先级表不变：COMMAND / RESTORED 只能从 RUNNING（pause）或恢复（restoreFrom）进入，不与熔断条件同真。

### 5.2 转移表增量（原 spec §5.1 之上）

```
RUNNING
  └─ /goal-pause（pauseByCommand）       → PAUSED(COMMAND)，清 pending/deadline
PAUSED(任一原因)
  ├─ /goal-resume（resume）             → RUNNING，四族计数清零，autoTurnPending=true（无 deadline）
  ├─ 任意用户消息 dispatch               → RUNNING（原路径；RESTORED 例外：不回 RUNNING、不清计数）
  └─ Esc                                → 仅 ESC 升级 CANCELLED；COMMAND/RESTORED/熔断 no-op（不变）
任意非终态
  └─ /goal-stop（clear）                → CLEARED，落盘
INACTIVE
  └─ restoreFrom(sid) 有非终态快照       → PAUSED(RESTORED)，换代
```

- `pauseByCommand()`：public，View 调用；门与现 `pause(ESC)` 相同（仅 RUNNING），原因 COMMAND。
- `resume()`：public；仅 PAUSED；置 pending 让空闲批 `goalSlotTick` 走 `takeAutoTurn` 路径——与 `activate` 首轮同机制，决策点复检（预算/轮数）天然复用。
- `reset()`：供 `switchContext` 调用（替代现在的 `clear("clear-context")`）→ INACTIVE，**不落盘**，换代。既有 `/clear` 场景测试若断言 CLEARED，改断言 INACTIVE。
- `restoreFrom(String sessionId)`：读 metadata → 恢复（§5.4）。调用方保证先 `reset()`。

### 5.3 持久化快照

- **键**：`session.metadata()["codetui.goal"]`，值 JSON，带 `"v":1` 版本字段（未知版本按缺失处理）。
- **字段**：condition、phase、pauseReason、turnsUsed、stalledStreak / errorStreak / evalFailures / protocolFailures、stateLedger、lastEvalReason、lastSummary、activatedAt、tokenSpent、evalTraces（≤8）、history（≤8 条 GoalTurnRecord：turn / evalReason / assistantTail / toolCallCount / userInterjection）。
  - history 入盘是本文决定：恢复后第一次评估仍能看到重启前几轮，评估器输入连续。体积上限 ≈ 8×2000 字符。
- **触发**：`publish(version > 0)` 之后、listener 通知完，`persistIfBound()`——每一次真实状态变化都写。纪律与评估结论落库相同：IO 不进监视器、失败只 `log.warn` 不抛、不影响状态机；未 bind 会话（桩路径）静默跳过。
- **写法**：`findById(sid)` 取当前 Session → 复制 metadata 并 put 键 → `Session.builder().id(sid).createdAt(原).expiresAt(原).metadata(新).build()` → `save`。
- **INACTIVE 一律不落盘**（不写、不删键）。这是堵一个真实窗口：`switchContext` 是 `reset()` → 换 id → `restoreFrom()` 三步非原子，一个已过 epoch 门、正要落盘的迟到回调若在窗口里进锁取快照，拿到的是 **INACTIVE + 新 id**——此时写盘或删键都会抹掉目标会话的快照，随后 `restoreFrom` 读到无键 → 目标会话的 goal 直接丢失。INACTIVE 不写，窗口无论怎么交错都伤不到目标会话。
- **线程与顺序契约**：`persistIfBound` 跑在调用方线程（UI 线程 / 评估线程 / reactive 线程），**同步写**、不引入写线程（免掉 `/exit` 时 `System.exit` 紧跟 `view.run()` 的 flush 问题）；每次写是整文件序列化 + 原子替换，goal 状态变化每轮 2–3 次、远低于事件频率，可接受。快照在 `persistIfBound` **落盘时刻锁内现取**（不是变更时取、延迟写），再用独立的 `persistLock` 把「取快照 → 写盘」整体串行（锁序 persistLock → this，别处不存在反向持锁）——后写者写的一定是取快照时刻的最新状态，评估线程与 UI 线程交错也不会把旧 `turnsUsed` 写回去。
- **Session 不存在 → debug 跳过，不算错误**。Session 记录由 `SessionMemoryAdvisor.before` 的 `findOrCreate` 在**首个回合开始时**才创建，全新会话上 `/goal <条件>` 的 `activate` / `takeAutoTurn` 两次落盘都找不到 Session，直到第一轮结束 `beginEvaluation` 才第一次真写盘——这是常态路径，不能打 WARN。**接受的窗口**：进程在首个自动轮结束前被杀，该 goal 无快照，`-c` 只能走「已失效」提示；不是 bug，不去「修」。
- **并发**：`save` 走仓库 `compute` 原子、不动 events/version，与事件 append/replace 互不覆盖；metadata 整键覆盖，goal 是该键唯一写方。

### 5.4 恢复流程（restoreFrom）

1. `findById(sid)` → metadata 取键 → 无 → 保持 INACTIVE。
2. JSON 解析失败 → `log.warn` + INACTIVE。
3. 锁内恢复字段；phase 非终态 → `PAUSED(RESTORED)`、pauseReason = RESTORED、pending / deadline / evalInFlight 清零、epoch 换代（旧在途评估回调按 epoch 丢弃）；终态原样。
4. **token 结转**：`TokenUsageAccumulator` 是进程内 `LongAdder`（重启归零），新增 `carriedSpent` = 快照 tokenSpent；`budgetExceededLocked` 与 `snapshot()` 的 spent 一律 `carriedSpent + Δ`，基线取恢复时刻的 accumulator 快照。`spentLocked()` 实现为 `carriedSpent + max(0, Δ)`（Δ 钳 ≥0，防换会话时 accumulator 归零产生的负增量吃掉结转值）。
5. 锁外 publish → persist（把 RESTORED 写回文件，幂等）。
6. 调用点：
   - `-c`：`CodeTuiApplication` 在 `assemble` 之后、`replayHistory` 之前调 `restoreFrom(sessionId)`；`replayHistory` 据结果打印 §3.5 提示行。
   - `/resume` / `/fork`：`CodingAgent.switchContext` 改为 `reset()` → 换 sessionId → `restoreFrom(target)`。顺序不能反：先换 id 再恢复，落盘才落在目标会话上（现状是先换 id 再 `clear()`——有了落盘会把 CLEARED 写到新会话）。
   - headless 不接 goal 线（原 spec 口径），不调 restoreFrom；文件里仍是 RUNNING，下次 TUI `-c` 照样落 RESTORED。

## 6. 涉及文件

| 文件 | 改动 |
|---|---|
| `agent/goal/PauseReason.java` | +COMMAND +RESTORED |
| `agent/goal/GoalManager.java` | pauseByCommand / resume / reset / restoreFrom；persistIfBound + 快照序列化（新 `GoalPersistentState` record）；carriedSpent；publish 后持久化 |
| `agent/goal/GoalStateSnapshot.java` | 结构不改；tokenSpent 在 `snapshot()` 内含结转 |
| `agent/CodingAgent.java` | switchContext：reset → 换 id → restoreFrom |
| `CodeTuiApplication.java` | `-c` 路径 restoreFrom + 把恢复结果传给 replayHistory |
| `ui/CodeTuiView.java` | COMMANDS +3；三条命令分支（`/goal-pause` 复用取消路径）；裸 `/goal` 多行；`goalNoticeIfTransitioned` 跳过 RESTORED |
| `ui/ConversationState.java` | replayHistory：按恢复结果打印提示行 |
| `ui/HistoryReplay.java` | 不改（hasGoalTraces 仍用于旧会话兜底） |
| `docs/guide/reference.md` | 命令表 +3 行、别名说明、跨会话恢复说明 |
| `docs/implementation-map.md` | goal 条目补 pause/resume/持久化 |
| `README.md` | 若有 goal 段落，同步一句 |

## 7. 测试策略

纪律同原 spec §11 + AGENTS.md：先红后绿；预期 warn 日志必须断言——code-tui 走 `logback-classic`，用 Logback `ListAppender`（照 `ModelPreferenceTest:122-132` 先例）；AGENTS.md 提的 `ExpectedLog` 是 patch 模块的 JUL 装置，拦不到 slf4j，这里不适用；fake 构造注入。

**状态机**（GoalManagerTest 或新 GoalManagerPauseResumeTest）：
- pauseByCommand：RUNNING→PAUSED(COMMAND)、pending/deadline 清；PAUSED/终态/INACTIVE no-op（version 不变）。
- pauseByEsc 在 PAUSED(COMMAND)/(RESTORED) 上 no-op（不升级）。
- resume：PAUSED（四种熔断 + ESC/COMMAND/RESTORED）→RUNNING、计数清零、pending=true、deadline=null；RUNNING/INACTIVE/终态 no-op。
- resume 后 takeAutoTurn：prompt 含目标/上轮结论/账本，turnsUsed+1；轮数已满→MAX_TURNS；预算（含结转）已超→BUDGET_EXCEEDED。
- RESTORED 上发普通消息：onUserDispatch 后仍 PAUSED(RESTORED)、计数不变、无 pending；随后 resume 正常回 RUNNING。

**持久化**（新 GoalPersistenceTest，FileSessionRepository 临时目录）：
- 每类变化（activate/pause/resume/verdict/terminate）都落键；round-trip 字段逐一相等（含 history/evalTraces）。
- restoreFrom：RUNNING 快照→PAUSED(RESTORED)；PAUSED(COMMAND)→RESTORED；终态原样；无键→INACTIVE；坏 JSON→INACTIVE + warn（ExpectedLog）。
- tokenSpent 结转：恢复后 budgetExceeded 以 carriedSpent 起算。
- reset 不落盘；reset 后直接触发 persist → 不写不删键（模拟 switchContext 窗口里的迟到落盘，目标会话快照必须完好）；restoreFrom 换代后旧 epoch 的 onVerdict 丢弃。
- 全新会话 activate：无 Session → 不写、无 WARN；直到 beginEvaluation 才首次落键。
- 交错：评估线程 onVerdict 与 UI 线程 takeAutoTurn 并发落盘（latch 控制先后），最终文件 turnsUsed 为最新值，旧快照不得覆盖。
- 仓库抛异常→warn、状态机不受影响（ExpectedLog）。
- fork 后新会话 metadata 含快照，restoreFrom(newId)→RESTORED。

**View**（CodeTuiViewGoalCommandTest 扩展）：
- `/goal-pause`：RUNNING + 在飞回合 → 回合取消 + PAUSED(COMMAND) + 命令版提示；终态→只提示。
- `/goal-resume`：PAUSED→RUNNING，下一空闲批 dispatch 自动轮。
- `/goal stop` / `/goal clear` 别名仍 CLEARED。
- 菜单：输入 `/goal` 首个匹配是裸 `/goal`；`/goal-p` 只匹配 `/goal-pause`；Tab 补全出完整名。
- 裸 `/goal`：INACTIVE 走 pushInfo 用法块且 notice 为空；RUNNING 面板末尾有「可用：/goal-pause · /goal-stop」。
- `/help` 含四条 `/goal` 行。
- `goalNoticeIfTransitioned` 对 RESTORED 不打印。

**恢复接线**：
- `-c` 路径：有快照→打印「上次会话有未完成的 goal：…— /goal-resume 继续」且不含「已失效」；无快照有痕迹→仍「已失效」。
- `/resume` 到带 goal 的会话→PAUSED(RESTORED) 且无重复变迁行。
- `/clear`：新会话 INACTIVE；旧会话文件 metadata 不被改成 CLEARED。
- 中断后恢复的会话形状：取消时零工具调用的轮 → 历史尾是 user，resume 派发后由既有 fold/sanitize 处理不出 400（照 CodingAgent 既有守卫测试写法）。

**变异测试**：对「reset 不落盘」「Esc 不升级 COMMAND」各做一次反向改动确认变红，再改回并确认工作树干净。

## 8. 留给实现者的决定

- `GoalPersistentState` 独立 record 还是 GoalManager 私有；Jackson mapper 复用仓库同款。
- `replayHistory` 的提示行：加参数，还是调用方先 push。
- `persistIfBound` 对 `onTurnCompleted` 这类只清 errorStreak 的变化也写（默认写——一致性优先，写入量与事件 append 同量级）。
- `/goal-resume` 与同时排队的 `/queue` 消息：现有 `onUserDispatch` 清 pending、用户轮先走，不必特殊处理。
- 状态栏 PAUSED 是否带原因（默认不带）。

## 9. 实现顺序建议

1. `PauseReason` + GoalManager 四个方法 + 状态机测试（纯逻辑，全 fake）
2. 快照序列化 + persistIfBound + restoreFrom + 持久化测试（临时目录真仓库）
3. CodingAgent.switchContext / CodeTuiApplication 接线 + 恢复接线测试
4. View：COMMANDS + 分支 + 裸 /goal + 提示 + View 测试
5. 文档（reference.md / implementation-map / README）+ 全量 `mvn -pl springai-code-tui -am test`

分支 `feature/goal-pause-resume`，`--no-ff` 合并。
