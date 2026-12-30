package io.github.javaside.springai.codetui.agent.compaction;

import java.util.Locale;

/** 仅将明确的摘要超限交给 SummaryAttemptGuard 去重；网络、限流和鉴权错误不能阻止重试。 */
final class SummarizerOverflow {

    /** cause chain 遍历深度上限(防环)。 */
    private static final int MAX_CAUSE_DEPTH = 8;

    private static final String[] OVERFLOW_MARKERS = {
            "context_length_exceeded", "prompt is too long", "maximum context length",
            "input too long", "context window", "最大上下文", "上下文长度", "输入过长",
    };

    private SummarizerOverflow() { }

    static boolean isOverflow(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++, current = current.getCause()) {
            String message = current.getMessage();
            if (message == null) continue;
            String lower = message.toLowerCase(Locale.ROOT);
            for (String marker : OVERFLOW_MARKERS) {
                if (lower.contains(marker)) return true;
            }
        }
        return false;
    }
}
