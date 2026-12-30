package io.github.javaside.springai.codetui.agent.compaction;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SummarizerOverflowTest {

    @Test
    void recognizesCommonOverflowVariantsCaseInsensitively() {
        assertTrue(SummarizerOverflow.isOverflow(new RuntimeException(
                "400 - {\"error\":{\"code\":\"context_length_exceeded\"}}")));
        assertTrue(SummarizerOverflow.isOverflow(new RuntimeException(
                "Prompt is too long: 195300 tokens > 190000 maximum")));
        assertTrue(SummarizerOverflow.isOverflow(new RuntimeException(
                "This model's MAXIMUM CONTEXT LENGTH is 65536 tokens.")));
        assertTrue(SummarizerOverflow.isOverflow(new RuntimeException("input too long for model")));
    }

    @Test
    void walksCauseChainForWrappedServerErrors() {
        // Spring AI 常把服务端 4xx 包在通用 RuntimeException 里
        RuntimeException wrapped = new RuntimeException("call failed",
                new IllegalStateException(new RuntimeException("maximum context length is 163857 tokens")));
        assertTrue(SummarizerOverflow.isOverflow(wrapped));
    }

    @Test
    void networkAndAuthErrorsAreNotOverflow() {
        assertFalse(SummarizerOverflow.isOverflow(new RuntimeException("connection reset by peer")));
        assertFalse(SummarizerOverflow.isOverflow(new RuntimeException("401 invalid api key")));
        assertFalse(SummarizerOverflow.isOverflow(new RuntimeException((String) null)));
        assertFalse(SummarizerOverflow.isOverflow(cyclicCause()));
    }

    private static RuntimeException cyclicCause() {
        RuntimeException a = new RuntimeException("network glitch");
        RuntimeException b = new RuntimeException("retry", a);
        a.initCause(b);   // 环:遍历必须有深度上限,不能死循环
        return a;
    }
}
