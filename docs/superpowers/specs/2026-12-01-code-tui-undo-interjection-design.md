# code-tui 撤回插话 / 排队消息（Ctrl+Z）设计

- 日期：2026-12-01
- 状态：已批准·已实现（计划：docs/superpowers/plans/2026-12-01-code-tui-undo-interjection.md）
- 基线：[interjection.md](../../../springai-code-tui/docs/guide/interjection.md)「怎么用」表三行；`Interjections` 类注释「变化通知纪律」
- 参考：Claude Code 无此功能（只有 Esc）；本设计是本项目自有增强

## 1. 背景与目标

插话（回合中 Enter）与 `/queue` 排队消息在送达前都钉在输入框上方，但**没有「只撤这一条」的操作**——唯一出口是 Esc，而 Esc 取消整个回合：插话侧未送达的全部放回输入框、排队侧直接丢弃。用户想收回刚敲错的那句、又不想打断正在跑的工具循环，做不到。

目标：一个按键撤回**最后一条**未送达的插话，放回输入框；插话空了再撤最后一条排队消息。不碰回合。

用户已拍板：

| 决策点 | 结论 |
|---|---|
| 入口形态 | 按键，不开面板（两个钉住的面板本身就是列表） |
| 范围 | 同一个键：先插话、后排队（与送达顺序一致） |
| 条数 | 只撤最后一条；再按撤前一条 |
| 撤回到哪 | 放回输入框、光标在末尾（改了重发或直接删都行） |
| 键 | Ctrl+Z（待用户最终确认，见 §4.1） |

## 2. 范围

**做**：`Ctrl+Z` 撤回最后一条未送达插话 → 输入框；插话空时撤最后一条排队消息（连 skill 一起带走）→ 输入框（skill 挂到 `pendingSkill`，与正常提交同形）；notice 提示；状态栏/面板提示文案加键名；`/help` 一行；文档同步。

**不做**：撤回中间某条（编号/面板）；撤回**已送达**的插话（话已出口，物理上不可取消）；修改 Esc 既有语义；编辑已送达的历史。

## 3. 用户可见行为

### 3.1 按键

| 场景 | 按 Ctrl+Z |
|---|---|
| 回合进行中，有未送达插话 | 最后一条从 `⤷` 面板消失，**追加到输入框当前文本末尾**（光标到末尾），notice `已撤回插话，可修改后重发` |
| 插话空、有排队消息 | 最后一条 `›` 消失，文本进输入框；若它带 skill，挂到 `pendingSkill`（输入框上方技能标签重现）；notice `已撤回排队消息`，若顶掉了已挂载的 skill 则追加「，技能 X 替换了 Y」（§5.6） |
| 两者都空 | 无操作，notice `没有可撤回的消息` |
| **空闲态** | 仍可用——回合刚结束时 `queued` 可能还有残留（出队前的窗口），撤回同样有效；无消息时同上 |
| 输入框已有草稿 | **追加不覆盖**：`草稿 + "\n" + 撤回文本`（Esc 回填用的是 `"\n"` 拼接，同口径） |

### 3.2 与 Esc 的关系

Esc 语义**不变**（取消回合 + 插话全部回填 + 排队丢弃）。两者区别一句话：**Esc 是「都别跑了」，Ctrl+Z 是「刚才那句不算」**。`/goal-pause` 复用 Esc 取消体，不受影响。

Esc 三项语义不变（取消回合 / 全部回填 / 排队丢弃）；唯一有意接受的偏离：回填在输入框**有草稿**时保留草稿（追加在其后）——重构前会覆盖草稿，属无意丢失，非设计。

### 3.3 提示文案

- 插话面板存在时，状态栏忙时行后缀现有 `插话 N 条`，改为 `插话 N 条 · Ctrl+Z 撤回`。忙时行（THINKING / RUNNING_TOOL / RETRYING）的 `qs`/`ijs` 片段无条件拼接、无宽度分级；唯一缓解是提示只写一处（插话优先），避免两段各挂一串。宽度预算（让 `Ctrl+Z 撤回` 片段先于 `Esc 取消` 让位）留作后续。
- 排队面板存在且插话为空时：`已排队 N 条 · Ctrl+Z 撤回`（键位提示挂在既有「已排队 N 条」计数段之后）。
- `/help`：在「快捷键」行后插一行 `消息：Ctrl+Z 撤回最后一条未送达的插话/排队消息 · Esc 取消回合`。

## 4. 方案选择

### 4.1 键位

- Ctrl+X：已占（取消附件）。
- Ctrl+H/I/J/M：终端控制字节歧义（Backspace/Tab/Enter），`onEditShortcut` 注释已说明不可用。
- Ctrl+U/K/W/A/E：readline 编辑键已占，不能撞肌肉记忆。
- **Ctrl+Z（选）**：直觉上就是「撤回」；readline 里是 suspend，但本应用自己解析按键（`onInputKey` → `hasCtrl() && isChar('z')`）、不经 tty 信号，与 Ctrl+X 同理可行。需用户在实机确认一次能到达（同 Ctrl+X 当年的验证方式）。
- 备选 Alt+Backspace 已被删词占用；F 键在部分终端不可靠。

### 4.2 顺序：先插话后排队的理由

送达顺序就是插话先（下一次模型调用）、排队后（回合结束）。撤回「最后一条」= 撤回**最晚会被听见**的那条，先清插话再清排队与用户对「队列」的心智模型一致。

### 4.3 放回输入框 vs 直接删除

- 直接删：只覆盖「不要了」。
- **放回输入框（选）**：同时覆盖「改了再发」——手滑、说错占多数；与 Esc 回填手感一致。

## 5. 实现

### 5.1 `Interjections.takeLastPending()`

```java
/** 撤回最后一条未送达插话（Ctrl+Z）。空队列 no-op（不通知、不推版本）。不触碰 delivered / anchor。 */
public Optional<String> takeLastPending()
```

锁内 `pollLast()`，非空才 `changed()`；锁外 `publish`。**只动 `pending`**——`delivered` 已送达不可撤，`anchorToolCallId` 与之绑定不动。

### 5.2 `ConversationState.takeLastQueued()`

```java
/** 撤回最后一条排队消息（Ctrl+Z）。空队列 no-op。 */
public Queued takeLastQueued()
```

镜像 `pollQueued()`，只是 `pollLast()`。`Queued` 是 public record，`skill` 字段一并返回。

### 5.3 `SubmitHandler` 门面

```java
default Optional<String> takeBackLastInterjection() { return Optional.empty(); }
default ConversationState.Queued takeBackLastQueued() { return null; }
```

`CodingAgent` 落地：前者委托 `interjections.takeLastPending()`（`interjections == null` → empty），后者委托 `state`——**不**，`CodingAgent` 持有的是 `AgentListener` 不是 `ConversationState`。排队队列在 View 侧（`ConversationState`），**撤回排队直接在 View 调 `state.takeLastQueued()`**，不经门面；门面只加 `takeBackLastInterjection` 一个。

### 5.4 View：`undoLastPendingMessage()`

```
1. onSubmit.takeBackLastInterjection() 有值 → 回填（见 5.5）、notice「已撤回插话…」、return HANDLED
2. state.takeLastQueued() 非 null → 回填文本；q.skill() != null → pendingSkill = q.skill()；notice「已撤回排队消息」
3. 否则 notice「没有可撤回的消息」
```

按键挂接位置：`onInputKey` 里 Ctrl+X 分支之后、历史回溯之前（同为 Ctrl+字母、必须在转交 textArea 前拦下，否则控制字符进输入框）。**不**放进 `onEditShortcut`——那张表是编辑键，且本操作在有消息时要吞键、无消息时也要吞（控制键漏进编辑器比无反馈更糟，Ctrl+X 同理）。

### 5.5 回填方式（与 Esc 回填同口径）

```java
String cur = inputState.text();
inputState.setText(cur.isEmpty() ? text : cur + "\n" + text);
inputState.moveCursorToEnd();
```

超长条目（`shouldCollapsePaste`）需重新折叠为 `[TEXTn]` 占位符，复用 `registerTextPlaceholder`——Esc 回填已有同款逻辑，抽成 `appendRefillToInput(String)` 两处共用（DRY，且避免折叠口径漂移）。

### 5.6 与 `pendingSkill` 的交互

撤回排队消息若带 skill，`pendingSkill` 若已有值 → **覆盖**（撤回的是用户更晚的操作，与 FIFO 一致；旧 skill 丢弃并在 notice 说明）。实际 `/queue` 带 skill 的场景极少（`/skill` 挂载 + `/queue`），不为此加复杂度。

## 6. 涉及文件

| 文件 | 改动 |
|---|---|
| `agent/interjection/Interjections.java` | `takeLastPending()` |
| `agent/seam/SubmitHandler.java` | `takeBackLastInterjection()` 默认方法 |
| `agent/CodingAgent.java` | 落地 `takeBackLastInterjection` |
| `ui/ConversationState.java` | `takeLastQueued()` |
| `ui/CodeTuiView.java` | Ctrl+Z 分支、`undoLastPendingMessage()`、`appendRefillToInput()`（从 Esc 回填抽出）、状态栏文案、`/help` 行 |
| `docs/guide/interjection.md` | 「怎么用」表加一行；「在界面上长什么样」提 Ctrl+Z |
| `docs/guide/reference.md` | 快捷键表加 Ctrl+Z 行 |
| `README.md` | 「回合中插话」段补一句（若有该段） |

## 7. 测试策略

先红后绿；View 测试用既有装置（`setInputForTest` / `feedKeyForTest` / `pollPending`）；插话侧用真 `Interjections`。

- **`Interjections`**（`InterjectionsTest` 或新类）：`takeLastPending` 取最后一条、其余保序；空队列返 empty 且 `uiVersion` 不变；**不触碰 delivered/anchor**（先 `offer`+`drainForInjection` 造 delivered，再 `offer` 一条，`takeLastPending` 后 `takeForHistory` 仍拿到原 delivered）。
- **`ConversationState`**：`takeLastQueued` 取最后一条含 skill；空 no-op 不通知；与 `pollQueued` 的 FIFO 语义互不干扰。
- **View**：(a) 插话两条 → Ctrl+Z → 面板剩 1 条、输入框文本 = 第 2 条、notice；(b) 再 Ctrl+Z → 第 1 条进输入框（追加、换行分隔）；(c) 再 Ctrl+Z → 排队消息进输入框、`pendingSkill` 复现；(d) 全空 → notice「没有可撤回」且输入框不变；(e) **回合仍在飞**（`state.isIdle()` 为 false 不变，`current` 不 dispose）；(f) 输入框有草稿时追加不覆盖；(g) 超长条目回填折叠为 `[TEXTn]`；(h) Esc 回填路径仍工作（回归 `CodeTuiViewInterjectionCancelTest`）；(i) `/help` 含 Ctrl+Z 行；(j) Ctrl+Z 字符不进输入框（`inputState.text()` 不含 `\u001a`）。
- **变异**：删 `publish` → (a) 面板不刷新应红；回填改成覆盖 → (f) 应红。

## 8. 留给实现者的决定

- `takeLastQueued` 命名 vs `pollLastQueued`（默认前者，与 `takeBackLastInterjection` 对仗）。
- 状态栏文案片段在窄终端降级分级里的归属（默认归次要帮助组，与 `/model` 同级）。——实现时未做分级：忙时行片段无条件拼接，见 §3.3；宽度预算留作后续。
- `appendRefillToInput` 是否顺带让 Esc 回填的 `"\n"` 拼接复用（默认是，零行为变化）。

## 9. 实现顺序建议

单个 feature 分支 `feature/undo-interjection`，两三个提交：(1) `Interjections`/`ConversationState`/门面 + 单测；(2) View 接线 + 测试 + 文档；(3) 全量回归、`--no-ff` 合并。
