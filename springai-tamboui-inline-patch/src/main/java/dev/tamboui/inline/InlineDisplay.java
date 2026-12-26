/*
 * Copyright TamboUI Contributors
 * SPDX-License-Identifier: MIT
 */
package dev.tamboui.inline;

import dev.tamboui.buffer.Buffer;
import dev.tamboui.buffer.Cell;
import dev.tamboui.layout.Rect;
import dev.tamboui.layout.Size;
import dev.tamboui.style.Style;
import dev.tamboui.terminal.AnsiCellWriter;
import dev.tamboui.terminal.AnsiStringBuilder;
import dev.tamboui.terminal.Backend;
import dev.tamboui.terminal.BackendFactory;
import dev.tamboui.text.Text;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.Writer;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * TamboUI 0.4.0 compatible inline display with differential frame submission.
 *
 * <p>The public surface remains compatible with 0.4.0. Unlike the upstream implementation, an
 * unchanged frame emits no terminal bytes, while changed frames are submitted as row-local cell
 * patches in one raw write and one flush.</p>
 */
public final class InlineDisplay implements AutoCloseable {
    private final int height;
    private final boolean autoWidth;
    private int width;
    private Buffer currentBuffer;
    private Buffer previousBuffer;
    private final PrintWriter out;
    private final Backend backend;
    private final SynchronizedOutput synchronizedOutput;
    private final boolean hardwareCursorVisible;
    private boolean initialized;
    private boolean released;
    private boolean shouldClearOnClose;
    private boolean previousFrameValid;
    private int lastCursorX;
    private int lastCursorY;
    private int currentHeight;
    private int printBatchDepth;
    private StringBuilder printBatch;
    /**
     * 光标带修复的剩余帧数。macOS 终端把 IME 预编辑串画在硬件光标处，其清理是<b>异步</b>的，
     * 且实测会越界擦坏<b>相邻行的右缘</b>（右竖线、顶边框尾段与圆角）；应用对预编辑全程收不到
     * 任何事件（取消时更是全无痕迹），差分渲染又认为这些格子未变化不会重画，损坏就此永驻。
     * 对策：任何触及光标行 ±1 的变更（编辑、删除、上屏、光标块移动）都武装本窗口，
     * 窗口内每帧把光标行 ±1 整行无擦除重写——覆写相同字形不可见，带外行仍严格差分。
     */
    private int cursorBandRepairFramesLeft;
    /**
     * 编辑活动后连续重申光标带的帧数，覆盖 IME 预编辑异步、可能滞后的清理。
     *
     * <p>换算成时长要乘调用方的实际帧间隔，<b>不是固定毫秒数</b>：code-tui 事件驱动后没有
     * 全局 tick，窗口内的重申帧由 runner 的 IME follow-up 一次性任务按 ~100ms/帧补排
     * （见 {@code InlineTuiRunner.IME_FOLLOW_UP_DELAY_MS}），窗口即 ~800ms。任何按写死毫秒
     * 等窗口耗尽的验证（如 pty 冒烟的 pump 时长）都必须按「帧数 × 当前帧间隔」重算，
     * 否则会随帧率调整静默错位。
     */
    private static final int CURSOR_BAND_REPAIR_FRAMES = 8;
    /** 光标带半径：光标行上下各一行（顶边框/底边框正好落在此带内）。 */
    private static final int CURSOR_BAND_RADIUS = 1;

    /** 诊断开关取值：system property 优先（启动参数 --force-fullredraw 等落成），env 兜底；
     *  1/true/yes（不区分大小写）为开，其余（含未设）为关。 */
    static boolean envFlag(String name) {
        String v = System.getProperty(name);
        if (v == null || v.isBlank()) {
            v = System.getenv(name);
        }
        return v != null && (v.equalsIgnoreCase("true") || v.equals("1") || v.equalsIgnoreCase("yes"));
    }

    /**
     * scrollback 打印模式开关（2026-10-01 Terminal.app 崩溃根因修复）：
     * <b>默认纯滚动模式</b>（Claude Code 语义：底行 CRLF 滚屏腾行 + EL 清残影 + live 区整块重画，
     * 全程无 ESC[1L 中部插行）。真机二分定案：ESC[1L 插行 + 每批 live 重申会触发 Apple Terminal
     * (2.15/470.2, macOS 26.5.2) 主线程内存管理崩溃（DisplayList/TSM 路径），纯滚动不触发。
     * 设 CODETUI_INSERT_LINES=1（或启动参数 --insert-lines）可回退旧插行行为作对照/逃生。
     */
    private final boolean SCROLL_APPEND = !envFlag("CODETUI_INSERT_LINES");

    // ── 异步 pty 写（根治「输出时打字卡死」，见 AsyncPtyWriter 类注释） ──
    /**
     * 异步写线程（null = 同步直写的旧行为，测试与未接线路径）。
     * 挂接后 {@link #submit} 只把整批字节入队，渲染线程永不阻塞在 write(2) 上。
     */
    private AsyncPtyWriter asyncWriter;
    /** 写线程排空回调（挂接时由调用方注入，用于唤醒延迟批重投；可为 null）。 */
    private volatile Runnable onWriterDrained;
    /**
     * 被拒收（writer 饱和）的延迟批队列：FIFO，条目数超 {@link #DEFERRED_BATCH_CAP}
     * 时最老两条<b>保序合并</b>（见 {@link #submit} 的兜底说明）。绝不丢弃——pty 是
     * 协议字节流，丢一段 = 花屏/丢内容；也绝不在渲染线程同步直写——那会把卡死的
     * write 原样引回（首版缺陷）。重投在渲染线程进行（{@link #retryDeferred()}，
     * 由 {@code onWriterDrained} 唤醒），保证与后续新批的相对顺序。
     *
     * <p><b>锁纪律（审核 M3）</b>：正常路径只在渲染线程触碰（submit/retryDeferred）；
     * 但 shutdown hook（cleanup→release/writeDirect 不碰队列）与 close 线程
     * （flushPendingForClose）在关停窗口可能并发——所有访问收进 {@link #deferredLock}，
     * 渲染线程自身无争用（单线程顺序拿锁），关停窗口互斥。
     */
    private final java.util.ArrayDeque<String> deferredBatches = new java.util.ArrayDeque<>();
    /** deferredBatches 的互斥锁（见上：关停窗口的 hook/close 并发防护）。 */
    private final Object deferredLock = new Object();
    /** 延迟批条目上限：超出即合并最老两条（字节总量由上层背压门控约束）。 */
    private static final int DEFERRED_BATCH_CAP = 4;

    InlineDisplay(int height, int width, Backend backend, PrintWriter out) {
        this(height, width, false, backend, out, SynchronizedOutput.systemDefault());
    }

    InlineDisplay(int height, int width, Backend backend, PrintWriter out, SynchronizedOutput synchronizedOutput) {
        this(height, width, false, backend, out, synchronizedOutput);
    }

    InlineDisplay(int height, int width, boolean autoWidth, Backend backend, PrintWriter out) {
        this(height, width, autoWidth, backend, out, SynchronizedOutput.systemDefault());
    }

    private InlineDisplay(int height, int width, boolean autoWidth, Backend backend, PrintWriter out,
                          SynchronizedOutput synchronizedOutput) {
        this.height = height;
        this.width = width;
        this.autoWidth = autoWidth;
        this.backend = backend;
        this.out = out;
        this.synchronizedOutput = synchronizedOutput;
        this.hardwareCursorVisible = hardwareCursorVisible();
        this.currentBuffer = Buffer.empty(Rect.of(width, height));
        this.previousBuffer = Buffer.empty(Rect.of(width, height));
    }

    public static InlineDisplay create(int height) throws IOException {
        return withBackend(height, BackendFactory.create());
    }

    public static InlineDisplay withBackend(int height, Backend backend) throws IOException {
        Size size = backend.size();
        return new InlineDisplay(height, size.width(), true, backend, createPrintWriter(backend));
    }

    public static InlineDisplay create(int height, int width) throws IOException {
        return withBackend(height, width, BackendFactory.create());
    }

    public static InlineDisplay withBackend(int height, int width, Backend backend) throws IOException {
        return new InlineDisplay(height, width, backend, createPrintWriter(backend));
    }

    private static PrintWriter createPrintWriter(Backend backend) {
        try {
            backend.writeRaw("");
            return new PrintWriter(new Writer() {
                @Override
                public void write(char[] cbuf, int off, int len) throws IOException {
                    backend.writeRaw(new String(cbuf, off, len));
                }

                @Override
                public void flush() throws IOException {
                    backend.flush();
                }

                @Override
                public void close() throws IOException {
                    flush();
                }
            }, true);
        } catch (UnsupportedOperationException | IOException e) {
            return new PrintWriter(System.out, true);
        }
    }

    public InlineDisplay clearOnClose() {
        shouldClearOnClose = true;
        return this;
    }

    public void render(BiConsumer<Rect, Buffer> renderer) {
        render(renderer, height, -1, -1);
    }

    public void render(BiConsumer<Rect, Buffer> renderer, int contentHeight, int cursorX, int cursorY) {
        ensureInitialized();
        syncWidth();
        // 刻意不钉底（不发 ESC[999B 跳屏幕末行）：live 区锚在启动光标处。纯滚动的腾行原语
        // 是「底行 CRLF 滚屏」，而 CRLF 未到屏幕底行前只是光标下移、到顶后自然转为滚屏——
        // 同一套字节序列位置无关（Claude Code 同语义）。钉底会让空的高窗口启动时 scrollback
        // 从屏幕底部往上长、上半屏永久留空，而 resize 重放（ScreenCleaner + ESC[H）是顶对齐的，
        // 两条锚定策略互相矛盾（用户实报：启动上半屏空白，拖动一次窗口大小就消失）。
        StringBuilder batch = new StringBuilder();
        int desiredHeight = Math.max(0, contentHeight);
        if (desiredHeight <= 0) {
            resizeDisplay(0, batch, null);
            currentBuffer = Buffer.empty(Rect.of(width, 0));
            submit(batch);
            return;
        }

        // ⚠ 顺序：先把新帧渲染进内存，再动终端。高度变化时 resizeDisplay 要拿新帧和上一帧比对，
        // 才知道增减的行在 live 区<b>顶部</b>还是底部——选错方向会逼出一次整区逐行重画，
        // 而那正是「输入框上下闪出两根线」的来源（见 resizeDisplay 注释）。
        if (currentBuffer.width() != width || currentBuffer.height() != desiredHeight) {
            currentBuffer = Buffer.empty(Rect.of(width, desiredHeight));
        }
        currentBuffer.clear();
        renderer.accept(currentBuffer.area(), currentBuffer);
        resizeDisplay(desiredHeight, batch, currentBuffer);

        int targetX = cursorX >= 0 && cursorY >= 0 ? cursorX : findLastContentPosition(currentBuffer, 0);
        int targetY = cursorX >= 0 && cursorY >= 0 ? cursorY : 0;
        targetX = Math.max(0, Math.min(targetX, Math.max(0, width - 1)));
        targetY = Math.max(0, Math.min(targetY, currentHeight - 1));

        if (previousFrameValid) {
            List<InlinePatch.PatchRun> runs = InlinePatch.runs(previousBuffer, currentBuffer);
            boolean bandTail = cursorBandRepairFramesLeft > 0;
            if (bandTail) cursorBandRepairFramesLeft--;
            if (!runs.isEmpty() || bandTail || lastCursorX != targetX || lastCursorY != targetY) {
                appendFramePatch(batch, runs, bandTail, targetX, targetY);
            }
        } else {
            // 首帧、宽度变化或快照失效后无法可靠差分：完整重画 live 区一次（每行先 EL）。
            appendFullRedraw(batch, currentBuffer, targetX, targetY);
        }
        submit(batch);

        Buffer swap = previousBuffer;
        previousBuffer = currentBuffer;
        currentBuffer = swap;
        previousFrameValid = true;
        lastCursorX = targetX;
        lastCursorY = targetY;
    }

    public void setLine(int line, String content) {
        if (line < 0 || line >= height) return;
        render((area, buffer) -> {
            if (previousFrameValid) copy(previousBuffer, buffer);
            buffer.setString(0, line, content, Style.EMPTY);
        }, height, -1, -1);
    }

    public void setLine(int line, Text text) {
        if (line < 0 || line >= height) return;
        render((area, buffer) -> {
            if (previousFrameValid) copy(previousBuffer, buffer);
            for (int x = 0; x < width; x++) buffer.set(x, line, Cell.EMPTY);
            if (!text.lines().isEmpty()) buffer.setLine(0, line, text.lines().get(0));
        }, height, -1, -1);
    }

    /** Starts a nestable scrollback print batch. */
    public void beginPrintBatch() {
        ensureInitialized();
        if (printBatchDepth++ == 0) printBatch = new StringBuilder();
    }

    /** Ends a print batch, submits all accumulated lines once, then redraws the live area once. */
    public void endPrintBatch() {
        if (printBatchDepth <= 0) return;
        if (--printBatchDepth == 0) {
            // 批处理只插行、不逐行重画 live 区；当 live 区已被推到屏幕底部时，插行会把它的
            // 底行挤出屏幕。此处必须完整重画一次把 live 区拉回屏幕底部——官方版是每行 println
            // 后立即重画，这里合并为每批一次（仍满足「一批至多一次 live 提交」）。
            // 注意：render() 结束时会交换 current/previous，已显示内容此刻在 previousBuffer。
            if (printBatch != null && !printBatch.isEmpty() && currentHeight > 0 && previousFrameValid) {
                appendLiveRestore(printBatch, previousBuffer, -1, -1);
            }
            submit(printBatch);
            printBatch = null;
        }
    }

    public void println(String message) {
        ensureInitialized();
        syncWidth();
        boolean ownBatch = printBatchDepth == 0;
        if (ownBatch) beginPrintBatch();
        try {
            if (currentHeight == 0) {
                printBatch.append(message).append("\r\n");
                return;
            }
            if (SCROLL_APPEND) {
                // 诊断模式（Claude Code 语义），一次 println 的正确序列（首版曾把正文写在 live 底行上、
                // 旧 live 顶行残影未清——画面越滚越乱，本版已修正）：
                // ① 光标到 live 底行（屏幕底行），CRLF 触发全屏上滚一行：旧 live 顶行上移到
                //    H-ch-1（正文行），其余 live 行上移一格，底行腾为空白；
                // ② 上移 ch 行到正文行，EL 清掉旧 live 顶行残影，写正文；
                // ③ 下移回底行（live 区仍占 [H-ch, H-1]），lastCursorY=ch-1 使 home=up(ch-1)
                //    恰落 live 顶——endPrintBatch 的 appendLiveRestore 整块覆写新旧残影。
                down(printBatch, currentHeight - 1 - lastCursorY);
                printBatch.append("\r\n");
                up(printBatch, currentHeight);
                printBatch.append("\u001b[K").append(message);
                down(printBatch, currentHeight);
                lastCursorX = 0;
                lastCursorY = currentHeight - 1;
            } else {
                appendHome(printBatch);
                // 必须在正文之前清行：写满终端后光标处于右边界 pending-wrap 状态，
                // 此时 EL 会在 Terminal.app 擦掉最后一个字符。先清再写，随后 CR/LF
                // 取消 pending wrap 并显式换行，仍保持「一次 println = 一物理行」。
                printBatch.append("\u001b[1L\u001b[K").append(message).append("\r\n");
                lastCursorX = 0;
                lastCursorY = 0;
            }
        } finally {
            if (ownBatch) endPrintBatch();
        }
    }

    public void println(Text text) {
        if (text.lines().isEmpty()) {
            println("");
            return;
        }
        syncWidth();
        Buffer temp = Buffer.empty(Rect.of(width, 1));
        temp.setLine(0, 0, text.lines().get(0));
        println(temp.toAnsiStringTrimmed());
    }

    /** 外部输出可能已移动光标，不能按旧位置向上擦行。通过同一写队列换行，保留所有在途输出。 */
    public void reanchorOnNewLine() {
        submit(new StringBuilder("\r\n"));
        lastCursorX = 0;
        lastCursorY = 0;
        currentHeight = 0;
        invalidateFrame();
    }

    /** Invalidates only the remembered live frame; the next render rebuilds that area once. */
    public void invalidateFrame() {
        previousFrameValid = false;
    }

    /**
     * 本帧之后是否还需要再画一帧（Task 8 按需 follow-up 帧的唯一信号源）。
     *
     * <p>返回 {@code cursorBandRepairFramesLeft > 0}：与 IME 光标带修复窗口<b>同源同寿命</b>。
     * 事件驱动 UI 关闭了全局 tick，光标带重申窗口（见 {@link #cursorBandRepairFramesLeft}
     * 的 8 帧计数）内的帧<b>只能</b>由调用方按需补排——本方法就是「补排判断」。
     *
     * <p>语义约束（有 {@code InlineDisplayDiffTest.needsFollowUpFrameTracksCursorBandRepairWindow} 钉）：
     * <ul>
     *   <li>触及光标带的变更武装窗口 → true；</li>
     *   <li>窗口逐帧消耗（每帧 render 自减一次）→ 剩余 &gt; 0 期间持续 true；</li>
     *   <li>计数耗尽且无新触发 → false（静止零输出，调用方停止补排）。</li>
     * </ul>
     *
     * <p>线程纪律：与 {@link #render} 同线程调用（渲染线程）；只读一个 int 字段。
     */
    public boolean needsFollowUpFrame() {
        return cursorBandRepairFramesLeft > 0;
    }

    public void release() {
        if (released) return;
        released = true;   // 先置位：恢复写可能超时放弃，绝不能因重入再试一次
        StringBuilder batch = new StringBuilder();
        if (shouldClearOnClose) appendClearDisplayArea(batch);
        batch.append('\r');
        int toBottom = currentHeight - 1 - lastCursorY;
        down(batch, toBottom);
        batch.append(AnsiStringBuilder.RESET).append("\u001b[?25h\u001b[0 q\r\n");
        String payload = synchronizedOutput.wrap(batch.toString());
        // 关停恢复序列（光标重现/复位/落底）<b>绕过异步 writer 有界直写</b>（审核 M2+B-1）：
        // ① writer 已 closed（close 先于 cleanup→release），submit 只会静默 no-op；
        // ② 但直写走 backend 的 PrintWriter——pty-writer 卡死在 write(2) 时它<b>持有
        // PrintWriter 内部锁</b>，直接同步写会无限期挂死退出线程（SIGTERM 的 shutdown
        // hook 同样挂死 → 进程杀不死）。故在一次性守护线程里写、join 有界等待：
        // 恢复序列发不出去（终端已死）就放弃——「可退出」优先于「退出时的完整性」。
        Thread releaser = new Thread(() -> writeDirect(payload), "pty-release");
        releaser.setDaemon(true);
        releaser.start();
        try {
            releaser.join(500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public int height() {
        return height;
    }

    public int width() {
        syncWidth();
        return width;
    }

    @Override
    public void close() throws IOException {
        if (!released) release();
        backend.close();
    }

    Buffer previousFrameForTest() {
        return previousBuffer.copy();
    }

    private void ensureInitialized() {
        if (initialized) return;
        try {
            if (hardwareCursorVisible) backend.showCursor();
            else backend.hideCursor();
            // 异步路径：初始化 flush 也走 writer（渲染线程上同步 flush 慢 pty 一样会卡）。
            if (asyncWriter != null) {
                asyncWriter.flush();
            } else {
                backend.flush();
            }
        } catch (IOException ignored) {
        }
        initialized = true;
    }

    private void syncWidth() {
        if (!autoWidth) return;
        try {
            int newWidth = backend.size().width();
            if (newWidth <= 0 || newWidth == width) return;
            width = newWidth;
            currentBuffer = Buffer.empty(Rect.of(width, currentHeight));
            previousBuffer = Buffer.empty(Rect.of(width, currentHeight));
            previousFrameValid = false;
            lastCursorX = 0;
            lastCursorY = 0;
        } catch (IOException ignored) {
        }
    }

    /**
     * 调整 live 区高度。
     *
     * <p><b>行加在顶部还是底部，决定了下一帧要不要整区重画</b>。本 TUI 的 live 区贴屏幕底部，
     * 内容也贴底（输入框与状态行永远是最后几行），高度变化几乎总是「顶部多/少一行」——流式预览行、
     * 计划/排队等面板都长在输入框上方。若照旧在<b>底部</b>加减行，输入框相对终端就整体挪了一行，
     * 逐行差分于是把每一行都判成变化；重画进行到一半时屏上同时存在新旧两条边框，用户看到的就是
     * 「输入框上下各多一根线，一闪又没，反复出现」（模型输出期间预览行不停增删，故一直在闪）。
     *
     * <p>改法：拿新帧与上一帧比一次行对齐方式；若「整体平移」比「顶部对齐」对上更多行，就用终端的
     * IL/DL 在 live 区<b>顶部</b>插/删行——终端一次原子上/下移，输入框与状态行相对屏幕纹丝不动，
     * 帧差随之缩到真正变化的那几行（常见情形是零行，一个字节都不必发）。平移没有更优时（例如新行
     * 确实加在底部）保持原有的底部增减，故不会比修复前更差。
     *
     * @param nextFrame 已渲染好的新帧；{@code null}（高度归零）时按底部增减处理
     */
    private void resizeDisplay(int newHeight, StringBuilder batch, Buffer nextFrame) {
        if (newHeight == currentHeight) return;
        int oldHeight = currentHeight;
        int delta = newHeight - oldHeight;
        boolean shiftRows = oldHeight > 0 && newHeight > 0 && previousFrameValid && nextFrame != null
                && shiftAlignsBetter(previousBuffer, nextFrame, delta);
        appendHome(batch);
        // shiftRows==false 且收缩时，DL 不能想当然地发在 newHeight 处（见下方分支注释）——
        // 提前算好「顶部有多少行本轮真的没变」，两处（发 DL 的位置 / 之后重新对齐内部快照）都要用同一个数，
        // 算错或算漏一处，内部快照和终端实际内容就会对不上，下一帧的差分要么白画、要么漏画。
        int shrinkPrefixLen = 0;
        if (delta > 0) {
            if (oldHeight > 0) down(batch, oldHeight - 1);
            for (int i = 0; i < delta; i++) batch.append("\r\n");
            // 从 0 高度生长时已向下走了 newHeight 行，必须退回 newHeight 行（而不是 newHeight-1），
            // 否则整个 live 区比预期低 1 行——「启动画面整体下移一行」的根源。
            up(batch, newHeight - (oldHeight > 0 ? 1 : 0));
            batch.append('\r');
            // 上面的换行只把 live 区向下撑开（贴底时即滚屏腾行）；这一步再把空行挪到顶部。
            if (shiftRows) batch.append("\u001b[").append(delta).append('L');
        } else if (shiftRows) {
            batch.append("\u001b[").append(-delta).append('M');   // 光标已在 live 区顶部，直接删顶部若干行
        } else {
            // ⚠ 不能用 down(newHeight)：newHeight 是「顶部稳定内容 + 底部稳定内容」两段之和
            // （例如 todo 面板 + 输入框/状态行），不是「顶部稳定内容」自己的行数。当顶部还有一块
            // 本轮没变的内容（todo/子 agent 面板挂在会缩放的 picker/slash-menu 上方）时，
            // down(newHeight) 会把光标落在变化区域中间，DL 从那里往下删，删掉的是「变化区域剩余
            // 部分 + 底部稳定内容」，唯独漏掉变化区域最前面几行——它们从此再没人删，永远停在屏幕上
            // （用户实报：反复开关 /model 选择器，斜杠菜单/选择器的头几行像鬼影一样越堆越多）。
            // 正确的删除起点是「顶部这次真的没变的行数」，用内容对比现算，不用高度差硬算。
            shrinkPrefixLen = previousFrameValid && nextFrame != null
                    ? commonPrefixLength(previousBuffer, nextFrame, Math.min(oldHeight, newHeight), delta)
                    : 0;
            down(batch, shrinkPrefixLen);
            batch.append('\r').append("\u001b[").append(-delta).append('M');
            up(batch, shrinkPrefixLen);
            batch.append('\r');
        }
        previousBuffer = previousFrameValid
                ? (delta < 0 && !shiftRows
                        ? InlinePatch.realignWithStablePrefix(previousBuffer, width, newHeight, shrinkPrefixLen, delta)
                        : InlinePatch.realign(previousBuffer, width, newHeight, shiftRows ? delta : 0))
                : Buffer.empty(Rect.of(width, newHeight));
        currentHeight = newHeight;
        lastCursorX = 0;
        lastCursorY = 0;
    }

    /**
     * 顶部 {@code [0, limit)} 内，{@code previous} 与 {@code next} 逐行相同的最长前缀长度——
     * 但只信任「贪心前缀之后，剩下的尾部整体按同一个 {@code delta} 平移能完全对上」的那段，
     * 更短的贪心结果一律回退。
     *
     * <p><b>为什么不能直接用贪心结果</b>：贪心只看「这一行文字碰巧一样」，分不清「这是没变的稳定面板」
     * 还是「变化区域头一行恰好长得和上一帧对应位置一样」。斜杠命令补全菜单就会撞上后者——过滤词从
     * 「/」收紧到「/m」再到「/model」，最靠前的匹配项全程都是 {@code /model}，那一行在收紧前后<b>逐字节相同</b>，
     * 贪心因此会把它算进「顶部稳定内容」（todo 面板）里，多吃进变化区域的第一行；删除操作从这一行
     * <b>之后</b>才开始，真正该删的那一行反而漏删、永远留在屏幕上。尾部校验能拦住这个巧合：只有当
     * 「候选边界之后的每一行都能用同一个 delta 解释」成立时，才说明候选边界真的落在了两段的分界线上，
     * 不是撞了运气。
     */
    private int commonPrefixLength(Buffer previous, Buffer next, int limit, int delta) {
        int n = 0;
        while (n < limit && rowsEqual(previous, n, next, n)) n++;
        while (n > 0 && !tailMatchesShift(previous, next, n, delta)) n--;
        return n;
    }

    /** {@code next} 从 {@code from} 行到末尾，是否整段都等于 {@code previous} 按 {@code delta} 平移后的对应行。 */
    private boolean tailMatchesShift(Buffer previous, Buffer next, int from, int delta) {
        for (int row = from; row < next.height(); row++) {
            if (!rowsEqual(previous, row - delta, next, row)) return false;
        }
        return true;
    }

    /**
     * 「内容整体平移 {@code delta} 行」是否比「顶部对齐」对上更多行。相等时返回 {@code false}：
     * 平移要多发一条 IL/DL，没有收益就不发。
     */
    private boolean shiftAlignsBetter(Buffer previous, Buffer next, int delta) {
        int shifted = 0;
        int aligned = 0;
        for (int row = 0; row < next.height(); row++) {
            if (rowsEqual(previous, row - delta, next, row)) shifted++;
            if (rowsEqual(previous, row, next, row)) aligned++;
        }
        return shifted > aligned;
    }

    private boolean rowsEqual(Buffer previous, int previousRow, Buffer next, int nextRow) {
        if (previousRow < 0 || previousRow >= previous.height()) return false;
        int cols = Math.min(previous.width(), next.width());
        for (int col = 0; col < cols; col++) {
            if (!previous.get(col, previousRow).equals(next.get(col, nextRow))) return false;
        }
        return true;
    }

    private void appendFramePatch(StringBuilder batch, List<InlinePatch.PatchRun> runs, boolean bandTail,
                                  int targetX, int targetY) {
        appendHome(batch);
        int row = 0;
        boolean bandTouched = false;
        try (AnsiCellWriter cells = new AnsiCellWriter(batch::append)) {
            for (InlinePatch.PatchRun run : runs) {
                if (run.row() > row) down(batch, run.row() - row);
                else if (run.row() < row) up(batch, row - run.row());
                batch.append('\r');
                right(batch, run.startCol());
                // 显式追踪视觉列：AnsiCellWriter 对 continuation 直接跳过且游标不推进，
                // 若 run 内 CJK 后跟 continuation 链，后续字符（光标反显、右竖线）会被写到
                // 错误列。每写一个非 continuation 字符前，若其列大于当前游标视觉列，先 right()。
                //
                // ⚠ 宽度口径必须是 TerminalWidth（序列感知），<b>不能</b>用 CharWidth：
                // cell symbol 可能是 keycap 组合（"9️⃣" = 9+FE0F+20E3），CharWidth 逐码点算 1、
                // 终端画 2。用 CharWidth 时模型以为光标还差 1 列 → 补发 ESC[1C → 终端共前进 3 列，
                // 每个 keycap 溢出 1 列；行宽超出终端后在 Terminal.app 上触发缓冲越界、整个终端
                // 无响应（2026-10-09 事故，jstack 抓不到因为 JVM 侧正常）。与 Buffer 布格
                // （shadow Buffer.setString 按 2 列布 keycap）严格同源，两处漂移即错位。
                int cursor = run.startCol();
                for (int col = run.startCol(); col < run.endColExclusive(); col++) {
                    Cell cell = currentBuffer.get(col, run.row());
                    if (cell.isContinuation()) continue;
                    if (col > cursor) {
                        right(batch, col - cursor);
                        cursor = col;
                    }
                    cells.writeCell(cell);
                    cursor += dev.tamboui.text.TerminalWidth.of(cell.symbol());
                }
                bandTouched |= Math.abs(run.row() - targetY) <= CURSOR_BAND_RADIUS;
                row = run.row();
            }
            // 光标带修复（见 cursorBandRepairFramesLeft 注释）：本帧有触及光标带的变更 → 立即重申
            // 并武装后续窗口；处于已武装窗口内 → 继续重申。整行覆写相同字形在终端上不可见，
            // 不用 EL（先擦后写才会闪）；窗口耗尽且无新触发时恢复静止零输出。
            if (bandTouched) cursorBandRepairFramesLeft = CURSOR_BAND_REPAIR_FRAMES;
            if (bandTouched || bandTail) {
                int from = Math.max(0, targetY - CURSOR_BAND_RADIUS);
                int to = Math.min(currentHeight - 1, targetY + CURSOR_BAND_RADIUS);
                for (int bandRow = from; bandRow <= to; bandRow++) {
                    if (bandRow > row) down(batch, bandRow - row);
                    else if (bandRow < row) up(batch, row - bandRow);
                    batch.append('\r');
                    appendRowOverwrite(batch, cells, currentBuffer, bandRow);
                    row = bandRow;
                }
            }
        }
        batch.append('\r');
        up(batch, row);
        down(batch, targetY);
        right(batch, targetX);
    }

    /**
     * 把 {@code source} 的一整行（0..最后内容格）覆写到终端当前行，不带 EL。
     * 调用前游标须已在该行行首；与 {@link #appendFramePatch} 相同地跳过 continuation 并显式定位。
     */
    private void appendRowOverwrite(StringBuilder batch, AnsiCellWriter cells, Buffer source, int row) {
        int lineEnd = findLastContentPosition(source, row);
        int cursor = 0;
        for (int col = 0; col < lineEnd; col++) {
            Cell cell = source.get(col, row);
            if (cell.isContinuation()) continue;
            if (col > cursor) {
                right(batch, col - cursor);
                cursor = col;
            }
            cells.writeCell(cell);
            cursor += dev.tamboui.text.TerminalWidth.of(cell.symbol());   // 序列口径，同 appendFramePatch
        }
    }

    /**
     * Full rewrite of the live area: move to its top, erase each row tail, write the row content,
     * then park the cursor. Used only for the first frame and after snapshot invalidation, when
     * stale terminal content must be removed.
     */
    private void appendFullRedraw(StringBuilder batch, Buffer source, int cursorX, int cursorY) {
        appendLiveArea(batch, source, cursorX, cursorY, true);
    }

    /**
     * 批末把 live 区恢复到屏幕底部，<b>逐行 EL</b>。
     *
     * <p><b>必须擦（2026-11-01 用户实报：⏱ 面板任务行行尾多一根横线）</b>：「不擦也干净」只在
     * live 区<b>形状不变</b>、restore 落点恰好是同一批旧行时成立。live 区高度一变（面板出现/消失、
     * 预览行增删），restore 写到的每一行落点是旧 live 的<b>另一行</b>——短行（面板行）落到长行
     * （满宽边框）上时，覆写只覆盖新内容那么宽，旧行尾（─…╮）残留在任务行后面。MiniVt/pyte
     * 重放均可复现（InlineDisplayOffBottomTest）。
     *
     * <p>EL 与行内容在同一次写入里紧贴发出（\r + EL + 内容），不支持同步输出的终端也看不到
     * 「边框先没后有」的行级中间帧。
     */
    private void appendLiveRestore(StringBuilder batch, Buffer source, int cursorX, int cursorY) {
        appendLiveArea(batch, source, cursorX, cursorY, true);
    }

    private void appendLiveArea(StringBuilder batch, Buffer source, int cursorX, int cursorY, boolean eraseRowTails) {
        if (currentHeight <= 0) return;
        appendHome(batch);
        try (AnsiCellWriter cells = new AnsiCellWriter(batch::append)) {
            for (int row = 0; row < currentHeight; row++) {
                // ⚠ 行间必须走 LF，不能换成 CUD（ESC[1B）：<b>底行的那次滚屏是刚需</b>。
                // println 用 ESC[1L 在 live 区顶部插行，把 live 区整体下推、底行被挤出屏幕；本次恢复
                // 写到最后一行时正落在屏幕底行，LF 触发滚屏才腾回那一行。改成 CUD 后光标在底行原地
                // 不动，状态行直接盖在输入框底边框上（用户实报「输入框和状态栏重叠」「输入框下面多
                // 一条边框线」），且此后 live 区顶部记账整体偏移一行，后续帧会把输入框画到 scrollback
                // 上、边打边吃掉已经输出的正文。
                if (row > 0) batch.append("\r\n");
                batch.append('\r');
                if (eraseRowTails) batch.append("\u001b[K");
                appendRowOverwrite(batch, cells, source, row);
            }
        }
        batch.append('\r');
        up(batch, currentHeight - 1);
        int tx = cursorX >= 0 ? cursorX : findLastContentPosition(source, 0);
        int ty = cursorY >= 0 ? cursorY : 0;
        down(batch, ty);
        right(batch, tx);
        lastCursorX = tx;
        lastCursorY = ty;
    }

    private void appendHome(StringBuilder batch) {
        batch.append('\r');
        up(batch, lastCursorY);
    }

    private void appendClearDisplayArea(StringBuilder batch) {
        appendHome(batch);
        for (int row = 0; row < currentHeight; row++) {
            if (row > 0) batch.append("\r\n");
            batch.append("\r\u001b[K");
        }
        up(batch, Math.max(0, currentHeight - 1));
        batch.append('\r');
    }

    private void submit(StringBuilder batch) {
        if (batch.isEmpty()) return;
        String payload = synchronizedOutput.wrap(batch.toString());
        if (asyncWriter != null) {
            // 异步路径：先重投历史延迟批（FIFO 保序），再投本批；被拒转延迟队列，
            // 渲染线程绝不在此阻塞——这正是「输出时打字卡死」的根治点。
            synchronized (deferredLock) {
                if (!deferredBatches.isEmpty()) {
                    retryDeferredLocked();
                }
                if (!asyncWriter.submit(payload)) {
                    deferredBatches.addLast(payload);
                    asyncWriter.armWakeup();   // 武装单发排空唤醒（onDrained→requestRender 驱动重投）
                    // 上限兜底：条目过多时<b>合并最老两条</b>（保序拼接），绝不在渲染线程
                    // 同步直写——直写会把「卡死的 write」原样引回渲染线程（首版缺陷）。
                    // 拼接在协议上安全：每个批的 home 定位假设前一批已落盘，FIFO 拼接
                    // 恰好维持该假设（字节序 = 批序）。字节总量由调用方背压门控约束
                    // （writer 饱和时上层停止再产出大输出）。
                    while (deferredBatches.size() > DEFERRED_BATCH_CAP) {
                        String first = deferredBatches.pollFirst();
                        String second = deferredBatches.pollFirst();
                        deferredBatches.addFirst(first + second);
                    }
                }
            }
            return;
        }
        writeDirect(payload);
    }

    /** 同步直写（旧路径；关停收尾）。 */
    private void writeDirect(String payload) {
        try {
            backend.writeRaw(payload);
            backend.flush();
        } catch (IOException ignored) {
            previousFrameValid = false;
        }
    }

    /**
     * 挂接异步写线程：此后 {@link #submit} 只入队，渲染线程永不阻塞在 pty 写上。
     *
     * @param writer      异步写线程（由 runner 创建并管理生命周期）
     * @param onDrained   写线程排空回调（在<b>写线程</b>上执行！只做唤醒，如
     *                    {@code requestRender}；绝不做任何 display 状态变更）
     */
    public void useAsyncWriter(AsyncPtyWriter writer, Runnable onDrained) {
        this.asyncWriter = writer;
        this.onWriterDrained = onDrained;
        if (writer != null) {
            writer.setDrainListener(() -> {
                Runnable callback = this.onWriterDrained;
                if (callback != null) {
                    callback.run();
                }
            });
        }
    }

    /**
     * 是否有被拒收的延迟批待重投（诊断/测试观测）。
     * 有延迟批意味着 writer 饱和过——渲染线程应在下一帧前调用 {@link #retryDeferred()}。
     */
    public boolean hasDeferredOutput() {
        synchronized (deferredLock) {
            return !deferredBatches.isEmpty();
        }
    }

    /**
     * 重投延迟批（渲染线程调用）：FIFO 逐批 {@code writer.submit}，仍被拒即停
     * （保序：后面的批不能插到前面）。通常由 {@code onDrained} 唤醒的下一帧触发；
     * {@code submit} 里也会在投新批前先尝试。
     */
    public void retryDeferred() {
        synchronized (deferredLock) {
            retryDeferredLocked();
        }
    }

    /** {@link #retryDeferred()} 的锁内实现（调用方必须持有 {@link #deferredLock}）。 */
    private void retryDeferredLocked() {
        while (!deferredBatches.isEmpty()) {
            String head = deferredBatches.peekFirst();
            if (!asyncWriter.submit(head)) {
                return;   // 仍饱和：剩余批保持 FIFO，等下一次唤醒
            }
            deferredBatches.pollFirst();
        }
    }

    /**
     * 关停收尾（渲染线程）：把延迟批与 writer 在途内容尽力排空——延迟批按序
     * 转投 writer（不落盘的旧路径），再等 writer 消化完（有界 {@code timeout}）。
     * 关停路径允许阻塞等待（响应性让位于完整性）。
     */
    public void flushPendingForClose(long timeout, java.util.concurrent.TimeUnit unit) {
        long deadlineNanos = System.nanoTime() + unit.toNanos(timeout);
        synchronized (deferredLock) {
            while (!deferredBatches.isEmpty() && asyncWriter != null && !asyncWriter.isDead()) {
                String head = deferredBatches.peekFirst();
                if (!asyncWriter.submit(head)) {
                    long remainMs = (deadlineNanos - System.nanoTime()) / 1_000_000;
                    if (remainMs <= 0 || !asyncWriter.awaitFlushed(remainMs,
                            java.util.concurrent.TimeUnit.MILLISECONDS)) {
                        break;   // 有界放弃：设备停摆/超时，剩余批丢弃（关停完整性让位于可退出）
                    }
                    continue;
                }
                deferredBatches.pollFirst();
            }
        }
        if (asyncWriter != null) {
            asyncWriter.flush();
            asyncWriter.awaitFlushed(timeout, unit);
        }
    }

    /**
     * 清屏屏障（审核 M-1/P2）：/clear 与 resize 重放前调用。
     *
     * <p><b>为什么必须有它</b>：清屏字节若直写（立即落屏）而 writer 队列里还积着
     * <b>更早提交</b>的旧会话批（终端慢时恰是常态），实际字节序变成「清屏 → 旧内容」
     * ——旧内容在已清空的屏上复活，且 ESC[3J 已发过无法再抹。更持久的伤害：在飞
     * 批自带的光标定位假设与已被调用方归零的记账失配，整屏错位且不能自愈。
     *
     * <p>动作：① 丢弃全部延迟批（调用方即将清屏重放，旧批的内容注定作废——
     * 语义性丢弃，与「绝不丢」纪律不冲突：清屏本身就是对这段内容的否定）；
     * ② 等 writer 在飞队列排空（有界 {@code timeout}）。
     *
     * @return true = 屏障成立（writer 已排空、延迟批已清），调用方可安全直写清屏；
     *         false = 排空超时/设备死亡——调用方必须降级（如改打一行分割线、
     *         跳过真清屏），绝不能在积压未清时直写清屏字节。
     */
    public boolean clearQueuedOutputAndBarrier(long timeout, java.util.concurrent.TimeUnit unit) {
        synchronized (deferredLock) {
            deferredBatches.clear();   // 清屏语义性丢弃（见注释）：重放由调用方负责
        }
        if (asyncWriter == null || asyncWriter.isDead()) {
            return true;   // 无异步层/设备已死：直写是唯一路径
        }
        asyncWriter.flush();
        return asyncWriter.awaitFlushed(timeout, unit);
    }

    private int findLastContentPosition(Buffer buffer, int line) {
        int column = findLastContentCellColumn(buffer, line);
        if (column < 0) return 0;
        // 序列口径（TerminalWidth）：末格若是 keycap 组合，占 2 列，行尾位置须含其第二列，
        // 否则整行覆写会在 keycap 处提前收尾。与差分游标、Buffer 布格同源。
        return Math.min(width, column + dev.tamboui.text.TerminalWidth.of(buffer.get(column, line).symbol()));
    }

    private int findLastContentCellColumn(Buffer buffer, int line) {
        for (int x = width - 1; x >= 0; x--) {
            Cell cell = buffer.get(x, line);
            if (!cell.isContinuation() && !cell.isEmpty()) return x;
        }
        return -1;
    }

    private static boolean hardwareCursorVisible() {
        String mode = System.getProperty("codetui.hardwareCursor", "auto").strip();
        if (mode.equalsIgnoreCase("always")) return true;
        if (mode.equalsIgnoreCase("never")) return false;
        return "Apple_Terminal".equalsIgnoreCase(System.getenv("TERM_PROGRAM"));
    }

    private static void copy(Buffer source, Buffer target) {
        int height = Math.min(source.height(), target.height());
        int width = Math.min(source.width(), target.width());
        for (int row = 0; row < height; row++) {
            for (int col = 0; col < width; col++) target.set(col, row, source.get(col, row));
        }
    }

    private static void up(StringBuilder out, int n) {
        if (n > 0) out.append("\u001b[").append(n).append('A');
    }

    private static void down(StringBuilder out, int n) {
        if (n > 0) out.append("\u001b[").append(n).append('B');
    }

    private static void right(StringBuilder out, int n) {
        if (n > 0) out.append("\u001b[").append(n).append('C');
    }
}
