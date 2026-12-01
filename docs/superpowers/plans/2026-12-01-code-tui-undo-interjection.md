# 撤回插话 / 排队消息（Ctrl+Z）实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 按 Ctrl+Z 撤回最后一条未送达的插话（放回输入框末尾），插话空时再撤最后一条 `/queue` 排队消息（连 skill 一起回来）；不碰回合。

**Architecture:** 数据层各加一个「取最后一条」方法（`Interjections.takeLastPending` / `ConversationState.takeLastQueued`），只动 pending、不碰 delivered；插话经 `SubmitHandler` 门面暴露给 View，排队队列本就在 View 侧直接调。View 在 `onInputKey` 的 Ctrl+X 分支之后加 Ctrl+Z 分支，回填逻辑从 Esc 回填抽成 `appendRefillToInput(String)` 两处共用。

**Tech Stack:** Java 17、TamboUI KeyEvent（`k.hasCtrl() && k.isChar('z')`，与 Ctrl+X 分支同写法）、JUnit 5 + 既有 View 测试装置（`setInputForTest` / `feedKeyForTest` / `inputTextForTest` / `pendingSkillForTest` / `ViewScreen.of`）。

**Spec:** `docs/superpowers/specs/2026-12-01-code-tui-undo-interjection-design.md`

## Global Constraints

- 语言级别锁 17；不引入新依赖。
- 单测命令：`mvn -pl springai-code-tui -am test -Dtest='<TestClass>' -Dsurefire.failIfNoSpecifiedTests=false`；全量 `mvn -pl springai-code-tui -am test`。禁止整仓 `mvn test`。
- 每条测试先看到红再最小实现到绿；每个 Task 一个提交，`type: 说明` 前缀、正文中文；功能与测试同一提交。
- 分支 `feature/undo-interjection`（从 `main` 切），不直接提交 `main`；完成后 `--no-ff` 合并。
- 注释写**为什么**，密度、命名照同文件。
- `Interjections` 锁纪律照旧：状态字段只在 `synchronized(this)` 内读写，锁内 `changed()`、锁外 `publish`；no-op（空队列）不推版本。
- 硬约束：`takeLastPending` **只动 `pending`**，不触碰 `delivered` / `anchorToolCallId` / `resumeNotice`（已送达的不可撤）。
- 硬约束：回填**追加不覆盖**——`草稿 + "\n" + 撤回文本`；超长条目（`shouldCollapsePaste`）重新折叠为 `[TEXTn]`；光标到末尾。
- 硬约束：Ctrl+Z **无论是否有消息都吞键**（`return HANDLED`）——控制字符漏进输入框比无反馈更糟（Ctrl+X 同理）。
- 硬约束：Esc 语义不变（取消回合 + 全部回填 + 排队丢弃）；`/goal-pause` 不受影响。
- 文案（spec §3.1/§3.3）：`已撤回插话，可修改后重发` / `已撤回排队消息` / `没有可撤回的消息`；状态栏 `插话 N 条 · Ctrl+Z 撤回`、`排队 N 条 · Ctrl+Z 撤回`；`/help` 行 `消息：Ctrl+Z 撤回最后一条未送达的插话/排队消息 · Esc 取消回合`。
- 路径前缀：`main/` = `springai-code-tui/src/main/java/io/github/javaside/springai/codetui/`，`test/` = `springai-code-tui/src/test/java/io/github/javaside/springai/codetui/`。

## Review Focus

1. **有未送达插话、同时也有排队消息时按 Ctrl+Z**：撤的是插话（不是排队），排队完好——Task 2 `undoPrefersInterjectionOverQueued`。
2. **Ctrl+Z 字符不得进输入框**：`inputTextForTest()` 不含 `\u001a`（控制字节歧义，与 Ctrl+X 同坑）——Task 2 `ctrlZCharNeverEntersInput`。
3. **撤回时回合在飞**：`state.isIdle()` 保持 false、`current` 不 dispose、工具循环不受影响——Task 2 `undoKeepsTurnRunning`。
4. **`takeLastPending` 后 `takeForHistory` 仍能拿到 delivered**：已送达的那条不被撤回吞掉（否则「模型看过、历史没有、用户也没有」）——Task 1 `takeLastPendingLeavesDeliveredAndAnchor`。
5. **空闲态（回合刚结束、排队未出队的窗口）按 Ctrl+Z**：仍能撤回排队消息——Task 2 `undoQueuedWhenIdle`。

---

### Task 1: 数据层——`takeLastPending` / `takeLastQueued` / 门面

**Files:**
- Modify: `main/agent/interjection/Interjections.java`（`takePendingOnly` 之后，约 :194）
- Modify: `main/agent/seam/SubmitHandler.java:297-311`（`takeBackInterjections` / `pendingInterjectionTexts` 旁）
- Modify: `main/agent/CodingAgent.java:1329-1342`（`takeBackInterjections` 旁）
- Modify: `main/ui/ConversationState.java:396-405`（`pollQueued` 之后）
- Test: `test/agent/interjection/InterjectionsTest.java`（新增 3 例）
- Test: `test/ui/ConversationStateQueueTest.java`（新增 2 例）

**Interfaces:**
- Produces:
  - `public Optional<String> Interjections.takeLastPending()` — 锁内 `pending.pollLast()`；空 → `Optional.empty()` 且不推版本；只动 `pending`
  - `default Optional<String> SubmitHandler.takeBackLastInterjection() { return Optional.empty(); }`
  - `CodingAgent.takeBackLastInterjection()`：`interjections == null ? Optional.empty() : interjections.takeLastPending()`
  - `public Queued ConversationState.takeLastQueued()` — 镜像 `pollQueued()`，`pollLast()`；空 → `null` 且不通知

- [ ] **Step 0: 建分支并提交 spec + 本计划**

  ```bash
  git checkout -b feature/undo-interjection
  git add docs/superpowers/specs/2026-12-01-code-tui-undo-interjection-design.md docs/superpowers/plans/2026-12-01-code-tui-undo-interjection.md
  git commit -m "docs: 撤回插话/排队消息（Ctrl+Z）设计稿与实施计划"
  ```

- [ ] **Step 1: 写失败测试 `InterjectionsTest`（追加）**

  ```java
  @Test
  @DisplayName("takeLastPending 取最后一条，其余保序")
  void takeLastPendingTakesNewestAndKeepsOrder() {
      Interjections q = new Interjections();
      q.offer("第一句");
      q.offer("第二句");
      q.offer("第三句");
      long before = q.uiVersion();
      assertEquals(java.util.Optional.of("第三句"), q.takeLastPending());
      assertEquals(List.of("第一句", "第二句"), q.pendingSnapshot());
      assertTrue(q.uiVersion() > before, "真实变化要推版本（面板刷新靠它）");
  }

  @Test
  @DisplayName("takeLastPending 空队列 no-op：empty 且不推版本")
  void takeLastPendingEmptyIsNoOp() {
      Interjections q = new Interjections();
      long before = q.uiVersion();
      assertEquals(java.util.Optional.empty(), q.takeLastPending());
      assertEquals(before, q.uiVersion());
  }

  @Test
  @DisplayName("takeLastPending 不碰 delivered 与锚：已送达的仍归补历史")
  void takeLastPendingLeavesDeliveredAndAnchor() {
      Interjections q = new Interjections();
      q.offer("已送达的");
      q.drainForInjection("call-1");                    // pending → delivered，锚 call-1
      q.offer("还没送的");
      assertEquals(java.util.Optional.of("还没送的"), q.takeLastPending());
      Interjections.Delivered d = q.takeForHistory().orElseThrow();
      assertEquals("已送达的", d.text(), "已送达那条不得被撤回吞掉");
      assertEquals("call-1", d.anchorToolCallId(), "锚随 delivered 原样保留");
  }
  ```

  `ConversationStateQueueTest`（追加）：

  ```java
  @Test
  void takeLastQueued_returnsNewestWithSkill_andKeepsFifoForRest() {
      ConversationState s = new ConversationState();
      s.enqueue("消息A", "skill-a");
      s.enqueue("消息B", null);
      s.enqueue("消息C", "skill-c");

      ConversationState.Queued last = s.takeLastQueued();
      assertEquals("消息C", last.text());
      assertEquals("skill-c", last.skill(), "skill 随消息一起回来，撤回后要重新挂到 pendingSkill");
      assertEquals(2, s.queuedCount());
      assertEquals("消息A", s.pollQueued().text(), "剩余仍按 FIFO 出队");
  }

  @Test
  void takeLastQueued_emptyReturnsNull() {
      ConversationState s = new ConversationState();
      assertNull(s.takeLastQueued());
      assertEquals(0, s.queuedCount());
  }
  ```

- [ ] **Step 2: 跑测试确认红**

  Run: `mvn -pl springai-code-tui -am test -Dtest='InterjectionsTest,ConversationStateQueueTest' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: 编译失败——`takeLastPending` / `takeLastQueued` 不存在。

- [ ] **Step 3: 实现**

  - `Interjections.takeLastPending()`：照 `takePendingOnly` 的锁骨架——
    ```java
    public Optional<String> takeLastPending() {
        String last;
        long version = 0L;
        synchronized (this) {
            last = pending.pollLast();
            if (last != null) version = changed();   // 空队列 no-op：不通知、不推版本
        }
        publish(version);
        return Optional.ofNullable(last);
    }
    ```
    javadoc 写明：只动 `pending`——`delivered` 已送达不可撤、`anchorToolCallId` 与之绑定不动；Ctrl+Z 是「刚才那句不算」，Esc 才是「都别跑了」。
  - `SubmitHandler`：在 `takeBackInterjections` 之后加 `default Optional<String> takeBackLastInterjection() { return Optional.empty(); }`（需 `import java.util.Optional;`，若文件已 import `java.util.List` 则同组追加）。
  - `CodingAgent`：`takeBackInterjections` 之后落地。
  - `ConversationState.takeLastQueued()`：镜像 `pollQueued()`，`queued.pollLast()`；`value != null` 才 `changed(UiDirty.VIEW | UiDirty.CONTROL)`。

- [ ] **Step 4: 跑测试确认绿**

  Run: 同 Step 2。Expected: PASS（InterjectionsTest 既有 + 3，QueueTest 既有 + 2）。
  再跑 `InterjectionsNotificationTest`、`CodingAgentInterjectionFacadeTest` 确认既有不受影响。

- [ ] **Step 5: Commit**

  ```bash
  git add springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/interjection/Interjections.java \
          springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/seam/SubmitHandler.java \
          springai-code-tui/src/main/java/io/github/javaside/springai/codetui/agent/CodingAgent.java \
          springai-code-tui/src/main/java/io/github/javaside/springai/codetui/ui/ConversationState.java \
          springai-code-tui/src/test/java/io/github/javaside/springai/codetui/agent/interjection/InterjectionsTest.java \
          springai-code-tui/src/test/java/io/github/javaside/springai/codetui/ui/ConversationStateQueueTest.java
  git commit -m "feat: 插话与排队队列各加「取最后一条」（Ctrl+Z 撤回的数据层，不碰 delivered）"
  ```

---

### Task 2: View 接线（Ctrl+Z 分支 + 回填共用）+ 文案 + 文档 + 全量回归

**Files:**
- Modify: `main/ui/CodeTuiView.java`：`onInputKey` Ctrl+X 分支之后（`:2169-2173`）、`cancelCurrentTurnForUser` 回填段（`:2264-2274`）、状态栏 `qs`/`ijs` 片段（`:5359-5365`）、`printHelp`（`:4174-4178`）
- Test: `test/ui/CodeTuiViewUndoInterjectionTest.java`（新建，10 例）
- Modify: `test/ui/TextPasteCollapseTest.java:219-225`（`CapturingHandler` 补 `takeBackLastInterjection`，新增一例折叠）
- Modify: `springai-code-tui/docs/guide/interjection.md`（「怎么用」表 + 界面段）
- Modify: `springai-code-tui/docs/guide/reference.md`（快捷键表 Ctrl+X 行之后）
- Modify: `springai-code-tui/README.md`（若有「回合中插话」段，补一句）
- Modify: `docs/superpowers/specs/2026-12-01-code-tui-undo-interjection-design.md:4`（状态 → 已实现）

**Interfaces:**
- Consumes: Task 1 的 `SubmitHandler.takeBackLastInterjection(): Optional<String>`、`ConversationState.takeLastQueued(): Queued`。
- Produces（全部 View 私有，无外部消费者）：
  - `private void undoLastPendingMessage()` — 顺序：插话 → 排队 → 无操作提示
  - `private void appendRefillToInput(String text)` — 追加不覆盖、超长折叠、光标到末尾；Esc 回填改为逐条调用它

- [ ] **Step 1: 写失败测试 `CodeTuiViewUndoInterjectionTest`**

  装置照 `CodeTuiViewInterjectionCancelTest`：替身 `Handler implements SubmitHandler` 持 `pending` 列表，**必须真的消费**（照 `CodeTuiViewInterjectionPanelTest` 的 `Handler` 注释——替身若退化成 no-op，「面板接错」的变异只会表现成面板空了）。`ViewScreen.of(v)` 读面板文本。

  ```java
  private static final class Handler implements SubmitHandler {
      final List<String> pending = new ArrayList<>();
      @Override public Disposable submit(String text) { return () -> {}; }
      @Override public void interject(String text) { pending.add(text); }
      @Override public int pendingInterjections() { return pending.size(); }
      @Override public List<String> pendingInterjectionTexts() { return List.copyOf(pending); }
      @Override public Optional<String> takeBackLastInterjection() {
          return pending.isEmpty() ? Optional.empty() : Optional.of(pending.remove(pending.size() - 1));
      }
  }

  private static KeyEvent ctrlZ() {
      return KeyEvent.ofChar('z', KeyModifiers.CTRL);   // KeyEvent 无 withCtrl()；javap 核实：ofChar(char, KeyModifiers)
  }

  private static CodeTuiView busyView(ConversationState s, Handler h) {
      CodeTuiView v = new CodeTuiView(s, h, Path.of("."));
      s.onTurnStarted(1);
      return v;
  }

  @Test void undoTakesNewestInterjectionIntoInput(@TempDir Path root) {
      ConversationState s = new ConversationState(); Handler h = new Handler();
      CodeTuiView v = busyView(s, h);
      h.interject("第一句"); h.interject("第二句");
      v.feedKeyForTest(ctrlZ());
      assertEquals("第二句", v.inputTextForTest(), "最后一条进输入框");
      assertEquals(List.of("第一句"), h.pending, "其余保序");
      assertFalse(ViewScreen.of(v).contains("第二句"), "面板上该消失");
      assertTrue(s.notice().contains("已撤回插话"), s.notice());
  }

  @Test void undoTwiceAppendsWithNewline(@TempDir Path root) {
      ConversationState s = new ConversationState(); Handler h = new Handler();
      CodeTuiView v = busyView(s, h);
      h.interject("第一句"); h.interject("第二句");
      v.feedKeyForTest(ctrlZ()); v.feedKeyForTest(ctrlZ());
      assertEquals("第二句\n第一句", v.inputTextForTest(), "再按一次撤前一条，追加不覆盖");
  }

  @Test void undoPrefersInterjectionOverQueued(@TempDir Path root) {
      ConversationState s = new ConversationState(); Handler h = new Handler();
      CodeTuiView v = busyView(s, h);
      h.interject("插话");
      s.enqueue("排队的", null);
      v.feedKeyForTest(ctrlZ());
      assertEquals("插话", v.inputTextForTest());
      assertEquals(1, s.queuedCount(), "排队消息不受影响");
  }

  @Test void undoFallsBackToQueuedWithSkill(@TempDir Path root) {
      ConversationState s = new ConversationState(); Handler h = new Handler();
      CodeTuiView v = busyView(s, h);
      s.enqueue("排队的", "git-commit-message");
      v.feedKeyForTest(ctrlZ());
      assertEquals("排队的", v.inputTextForTest());
      assertEquals("git-commit-message", v.pendingSkillForTest(), "skill 重新挂载");
      assertEquals(0, s.queuedCount());
      assertTrue(s.notice().contains("已撤回排队消息"), s.notice());
  }

  @Test void undoQueuedWhenIdle(@TempDir Path root) {
      ConversationState s = new ConversationState(); Handler h = new Handler();
      CodeTuiView v = new CodeTuiView(s, h, Path.of("."));
      s.enqueue("回合刚结束还在排队的", null);           // 空闲态（出队前的窗口）
      v.feedKeyForTest(ctrlZ());
      assertEquals("回合刚结束还在排队的", v.inputTextForTest(), "空闲态也能撤排队");
  }

  @Test void undoKeepsTurnRunning(@TempDir Path root) {
      ConversationState s = new ConversationState(); Handler h = new Handler();
      CodeTuiView v = busyView(s, h);
      h.interject("那句");
      v.feedKeyForTest(ctrlZ());
      assertFalse(s.isIdle(), "撤回不取消回合");
      assertEquals("", s.notice().replace("已撤回插话，可修改后重发", ""), "不得出现「已取消当前回合」：" + s.notice());
  }

  @Test void undoEmptyOnlyNotices(@TempDir Path root) {
      ConversationState s = new ConversationState(); Handler h = new Handler();
      CodeTuiView v = busyView(s, h);
      v.setInputForTest("草稿");
      v.feedKeyForTest(ctrlZ());
      assertEquals("草稿", v.inputTextForTest(), "无消息时输入框不变");
      assertTrue(s.notice().contains("没有可撤回的消息"), s.notice());
  }

  @Test void undoAppendsToExistingDraft(@TempDir Path root) {
      ConversationState s = new ConversationState(); Handler h = new Handler();
      CodeTuiView v = busyView(s, h);
      v.setInputForTest("正在打的草稿");
      h.interject("撤回的");
      v.feedKeyForTest(ctrlZ());
      assertEquals("正在打的草稿\n撤回的", v.inputTextForTest(), "追加不覆盖");
  }

  @Test void ctrlZCharNeverEntersInput(@TempDir Path root) {
      ConversationState s = new ConversationState(); Handler h = new Handler();
      CodeTuiView v = busyView(s, h);
      v.feedKeyForTest(ctrlZ());
      assertFalse(v.inputTextForTest().contains("\u001a"), "控制字符漏进输入框");
      assertEquals("", v.inputTextForTest());
  }

  @Test void helpListsCtrlZ(@TempDir Path root) {
      ConversationState s = new ConversationState(); Handler h = new Handler();
      CodeTuiView v = new CodeTuiView(s, h, Path.of("."));
      v.setInputForTest("/help"); v.feedKeyForTest(KeyEvent.ofKey(KeyCode.ENTER));
      List<String> lines = new ArrayList<>();
      for (ConversationState.OutputLine ol; (ol = s.pollPending()) != null; ) lines.add(ol.text());
      assertTrue(lines.stream().anyMatch(l -> l.contains("Ctrl+Z") && l.contains("撤回")), lines.toString());
  }
  ```

  `TextPasteCollapseTest` 追加。**不要动 `CapturingHandler` record**（两参构造被 `:221` 等既有用例直接调用，加组件会连带改它们）——在测试内用匿名 `SubmitHandler`，照 `:89-93` 的 record 形状并多实现 `takeBackLastInterjection`：

  ```java
  @Test
  @DisplayName("Ctrl+Z 撤回超长插话：回填必须重新折叠")
  void undoRefillReFoldsLongInterjection(@TempDir Path root) throws Exception {
      String full = log(40, 50);
      SubmitHandler handler = new SubmitHandler() {
          @Override public reactor.core.Disposable submit(String text) { return null; }
          @Override public java.util.Optional<String> takeBackLastInterjection() { return java.util.Optional.of(full); }
      };
      CodeTuiView v = view(root, handler);
      v.feedKeyForTest(KeyEvent.ofChar('z', dev.tamboui.tui.event.KeyModifiers.CTRL));
      assertEquals("[TEXT1]", v.inputTextForTest(), "撤回的全文必须重新折叠，否则输入框被顶飞");
  }
  ```

- [ ] **Step 2: 跑测试确认红**

  Run: `mvn -pl springai-code-tui -am test -Dtest='CodeTuiViewUndoInterjectionTest,TextPasteCollapseTest' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: `undoTakesNewestInterjectionIntoInput`（输入框空、面板仍在）等 9 例红；`helpListsCtrlZ` 红；`ctrlZCharNeverEntersInput` 视修复前的转交行为——若 `\u001a` 进了输入框则红，正是要堵的洞；若本就绿（`feedKeyForTest` 已过滤控制字符），它在 Step 5(c) 作为变异守卫仍有价值。

- [ ] **Step 3: 实现 View**

  - **按键分支**（`onInputKey`，Ctrl+X 分支之后、历史回溯之前）：
    ```java
    // 撤回最后一条未送达的插话/排队消息（Ctrl+Z）。同 Ctrl+X 必须在转交 textArea 前拦下；
    // 无消息时也吞键——控制键漏进编辑器比无反馈更糟。readline 里 Ctrl+Z 是 suspend，
    // 但本应用自己解析按键、不经 tty 信号（与 Ctrl+X 同理）。
    if (k.hasCtrl() && k.isChar('z')) {
        undoLastPendingMessage();
        return EventResult.HANDLED;
    }
    ```
  - **`undoLastPendingMessage()`**：
    ```
    Optional<String> ij = onSubmit.takeBackLastInterjection();
    if (ij.isPresent()) { appendRefillToInput(ij.get()); state.setNotice("已撤回插话，可修改后重发"); return; }
    ConversationState.Queued q = state.takeLastQueued();
    if (q != null) {
        appendRefillToInput(q.text());
        if (q.skill() != null) pendingSkill = q.skill();   // 覆盖：撤回的是更晚的操作
        state.setNotice("已撤回排队消息");
        return;
    }
    state.setNotice("没有可撤回的消息");
    ```
  - **`appendRefillToInput(String text)`**（从 `cancelCurrentTurnForUser` 抽出）：
    ```java
    String piece = shouldCollapsePaste(text) ? registerTextPlaceholder(text) : text;
    String cur = inputState.text();
    inputState.setText(cur.isEmpty() ? piece : cur + "\n" + piece);
    inputState.moveCursorToEnd();
    ```
    Esc 回填段改为 `for (String s : refill) appendRefillToInput(s);`——**行为零变化**：原来一次 `setText` 拼接、现在逐条追加，结果字串相同（空草稿时 `setText(piece)`；多条时 `"a" + "\n" + "b"`）。
  - **状态栏**（`:5359-5365`）：`qs` 改为 `q > 0 ? " · 已排队 " + q + " 条" + (ij == 0 ? " · Ctrl+Z 撤回" : "") : ""`（插话为空时才在排队片段上提示，避免两处都写）；`ijs` 改为 `ij > 0 ? " · 插话 " + ij + " 条 · Ctrl+Z 撤回" : ""`。注意 `qs`/`ijs` 声明顺序——`ij` 要先于 `qs` 声明。
  - **`printHelp`**：快捷键行后插 `state.pushInfo("消息：Ctrl+Z 撤回最后一条未送达的插话/排队消息 · Esc 取消回合");`

- [ ] **Step 4: 跑测试确认绿**

  Run: 同 Step 2。Expected: PASS（新 10 例 + TextPasteCollapseTest 既有 + 1）。
  再跑回归：`CodeTuiViewInterjectionCancelTest`、`CodeTuiViewInterjectionPanelTest`、`CodeTuiViewInterjectionStatusTest`、`CodeTuiViewInterjectionRouteTest`、`CodeTuiViewCancelNoticeTest`、`CodeTuiViewGoalCommandTest`、`CodeTuiViewGoalSlotTest`（Esc/`/goal-pause` 回填路径）、`CodeTuiViewSlashMenuTest`。

- [ ] **Step 5: 变异测试（两处）**

  (a) `undoLastPendingMessage` 里删掉 `appendRefillToInput` 调用 → `undoTakesNewestInterjectionIntoInput` 应红；
  (b) `appendRefillToInput` 改成 `inputState.setText(piece)`（覆盖）→ `undoAppendsToExistingDraft` 与 `undoTwiceAppendsWithNewline` 应红；
  (c) Ctrl+Z 分支改成 `return EventResult.UNHANDLED` → `ctrlZCharNeverEntersInput` 应红（若 Step 2 时它本就红，这里确认修复后绿、改坏后红）。
  改回，确认绿。

- [ ] **Step 6: 文档**

  - `interjection.md`「怎么用」表在 Esc 行之前插一行：`| 刚才那句不算了，但别停 | Ctrl+Z | 最后一条未送达的插话放回输入框；插话空了撤最后一条 /queue 消息 |`；表后补一句「Esc 是「都别跑了」，Ctrl+Z 是「刚才那句不算」——前者取消整个回合，后者不碰回合」。「在界面上长什么样」的示例状态栏行加 `· Ctrl+Z 撤回`。
  - `reference.md` 快捷键表 Ctrl+X 行之后：`| Ctrl+Z | 撤回最后一条未送达的插话（放回输入框，可改后重发）；插话空了撤最后一条 /queue 排队消息。不取消回合——那是 Esc |`
  - `README.md`：`grep -n "插话" README.md`，在「回合中插话」段补一句同义。
  - spec 状态行改 `- 状态：已批准·已实现（计划：docs/superpowers/plans/2026-12-01-code-tui-undo-interjection.md）`。

- [ ] **Step 7: 全量回归 + Commit + 合并**

  Run: `mvn -pl springai-code-tui -am test`。Expected: BUILD SUCCESS、0 Failures（带 key 时 `HeadlessSmokeTest` 若因 402 失败与本分支无关，按 CI 等价配置 `env -u` 五个 key 复跑确认）。

  ```bash
  git add springai-code-tui/src/main/java/io/github/javaside/springai/codetui/ui/CodeTuiView.java \
          springai-code-tui/src/test/java/io/github/javaside/springai/codetui/ui/CodeTuiViewUndoInterjectionTest.java \
          springai-code-tui/src/test/java/io/github/javaside/springai/codetui/ui/TextPasteCollapseTest.java
  git commit -m "feat: Ctrl+Z 撤回最后一条未送达插话/排队消息（放回输入框、不碰回合），回填与 Esc 共用"
  git add springai-code-tui/docs/guide/interjection.md springai-code-tui/docs/guide/reference.md springai-code-tui/README.md \
          docs/superpowers/specs/2026-12-01-code-tui-undo-interjection-design.md
  git commit -m "docs: interjection/reference/README 补 Ctrl+Z 撤回，spec 状态回填"
  git status --short            # 期望空
  ```
  合并由控制器在整分支审查后执行：`git checkout main && git merge --no-ff feature/undo-interjection -m "merge: feature/undo-interjection —— Ctrl+Z 撤回插话/排队消息"`，合并后复跑全量。

---

## 变异测试清单（汇总备查）

| 改坏什么 | 应变红的测试 |
|---|---|
| `takeLastPending` 改成 `pollFirst` | Task 1 `takeLastPendingTakesNewestAndKeepsOrder` |
| `takeLastPending` 顺手清 `delivered` | Task 1 `takeLastPendingLeavesDeliveredAndAnchor` |
| `takeLastQueued` 改成 `poll()` | Task 1 `takeLastQueued_returnsNewestWithSkill_andKeepsFifoForRest` |
| `undoLastPendingMessage` 先查排队再查插话 | Task 2 `undoPrefersInterjectionOverQueued` |
| `appendRefillToInput` 覆盖而非追加 | Task 2 `undoAppendsToExistingDraft` / `undoTwiceAppendsWithNewline` |
| Ctrl+Z 分支返回 UNHANDLED | Task 2 `ctrlZCharNeverEntersInput` |
| 回填不折叠超长条目 | Task 2 `TextPasteCollapseTest.undoRefillReFoldsLongInterjection` |

每次改坏→红→改回→绿，最后 `git status --short` 为空。
