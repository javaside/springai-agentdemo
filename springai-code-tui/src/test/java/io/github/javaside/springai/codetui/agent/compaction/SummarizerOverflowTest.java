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
                "This model's MAXIMUM CONTEXT LENGTH is 65536 tokens. You requested 65537 tokens.")));
        assertTrue(SummarizerOverflow.isOverflow(new RuntimeException("input too long for model")));
    }

    @Test
    void walksCauseChainForWrappedServerErrors() {
        // Spring AI 常把服务端 4xx 包在通用 RuntimeException 里
        RuntimeException wrapped = new RuntimeException("call failed",
                new IllegalStateException(new RuntimeException(
                        "maximum context length is 163857 tokens. However, you requested 170000 tokens.")));
        assertTrue(SummarizerOverflow.isOverflow(wrapped));
    }

    @Test
    void networkAndAuthErrorsAreNotOverflow() {
        assertFalse(SummarizerOverflow.isOverflow(new RuntimeException("connection reset by peer")));
        assertFalse(SummarizerOverflow.isOverflow(new RuntimeException("401 invalid api key")));
        assertFalse(SummarizerOverflow.isOverflow(new RuntimeException((String) null)));
        assertFalse(SummarizerOverflow.isOverflow(cyclicCause()));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "{\"error\":{\"code\":\"context_window_exceeded\"}}",
            "{\"error\":{\"type\":\"prompt_too_long\"}}",
            "{\"code\":\"input_too_long\"}",
            "{\"error\":{\"message\":\"This model's maximum context length is 8192 tokens. However, your messages resulted in 9000 tokens. Please reduce the length of the messages.\"}}",
            "This model's maximum context length is 8192 tokens. However, you requested 9000 tokens "
                    + "(8000 in the messages, 1000 in the completion). Please reduce the length of the messages or completion.",
            "This model's maximum context length is 8192 tokens. However, your messages resulted in 9000 tokens. "
                    + "Please reduce the length of the messages or tools.",
            "Prompt is too long: 9000 tokens > 8192 maximum. Please shorten your prompt.",
            "Prompt too long: 9000 > 8192. Please reduce token count.",
            "Prompt too long: 9000 > 8192. Please reduce the token count.",
            "The input token count (9000) exceeds the maximum number of tokens allowed (8192). Please reduce your input.",
            "The input token count (9000) exceeds the maximum number of tokens allowed (8192).",
            "Context length exceeded: 9000 tokens > 8192 tokens",
            "Input length 9000 exceeds the maximum context length of 8192 tokens.",
            "Input is too long: 9000 tokens > 8192 maximum",
            "上下文长度超过限制：9000 > 8192"
    })
    void requiresEligibleServerStatusForWithdrawal(String body) {
        for (int status : new int[]{400, 413, 422, 401, 404, 429, 503}) {
            var failure = new org.springframework.web.client.RestClientResponseException("error", status, "", null,
                    body.getBytes(java.nio.charset.StandardCharsets.UTF_8), java.nio.charset.StandardCharsets.UTF_8);
            boolean eligible = status == 400 || status == 413 || status == 422;
            org.junit.jupiter.api.Assertions.assertEquals(eligible, SummarizerOverflow.serverRejected(failure));
            org.junit.jupiter.api.Assertions.assertEquals(eligible, SummarizerOverflow.isOverflow(failure));
        }
        var translated = new RuntimeException("400 - " + body);
        assertTrue(SummarizerOverflow.isOverflow(translated));
        assertFalse(SummarizerOverflow.serverRejected(translated));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "{\"error\":{\"message\":\"invalid field: prompt_too_long\",\"input\":{\"code\":\"input_too_long\"}}}",
            "{\"error\":{\"code\":\"max_tokens_exceeded\"}}",
            "{\"error\":{\"type\":\"rate_limit_exceeded\"}}",
            "This model's MAXIMUM CONTEXT LENGTH is 65536 tokens.",
            "maximum context length is 163857 tokens",
            "{\"error\":{\"message\":\"This model's maximum context length is 8192 tokens.\"}}",
            "maximum context length is 8192 tokens. You requested 8192 tokens.",
            "maximum context length is 8192 tokens. However, your messages resulted in 800 tokens.",
            "maximum context length is 8192 tokens. You requested 9000 tokens. Echoed from prompt.",
            "The input token count (8191) exceeds the maximum number of tokens allowed (8192).",
            "Input length 8192 exceeds the maximum context length of 8192 tokens.",
            "Prompt is too long: 12 tokens > 8192 maximum",
            "Prompt too long: 8191 > 8192. Please reduce token count.",
            "Prompt too long: 9000 > 8192. Please reduce the token count. Echoed from prompt.",
            "Prompt too long: 9000 > 8192. Please reduce token count or tools.",
            "Context length exceeded: 8192 tokens > 8192 tokens",
            "上下文长度超过限制：9000 > 0",
            "Input is too long: 99999999999999999999999 tokens > 8192 maximum",
            "maximum context length is 8192 tokens; requested model not found",
            "input too long: 12 tokens echoed from prompt",
            "invalid parameter: context length exceeded: 9000 tokens > 8192 tokens",
            "max_tokens 9000 exceeds the maximum context length of 8192 tokens.",
            "context length is 8192 tokens",
            "input length 9000 exceeds the maximum file size of 8192 bytes"
    })
    void excludesEchoesAndUnrelatedLimits(String body) {
        var failure = new org.springframework.web.client.RestClientResponseException("error", 400, "", null,
                body.getBytes(java.nio.charset.StandardCharsets.UTF_8), java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(SummarizerOverflow.serverRejected(failure), body);
        assertFalse(SummarizerOverflow.isOverflow(new RuntimeException("400 - " + body)), body);
    }

    private static RuntimeException cyclicCause() {
        RuntimeException a = new RuntimeException("network glitch");
        RuntimeException b = new RuntimeException("retry", a);
        a.initCause(b);   // 环:遍历必须有深度上限,不能死循环
        return a;
    }
}
