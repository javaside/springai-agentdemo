package io.github.javaside.springai.codetui.agent.compaction;

import com.openai.errors.OpenAIServiceException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import tools.jackson.databind.ObjectMapper;

import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;

/** 主请求撤回只信服务端；同步摘要还兼容 Spring AI 转译后的明确错误。 */
public final class SummarizerOverflow {
    private static final ObjectMapper JSON = new ObjectMapper();

    private SummarizerOverflow() { }

    public static boolean serverRejected(Throwable failure) {
        return classify(failure, false);
    }

    static boolean isOverflow(Throwable failure) {
        return classify(failure, true);
    }

    private static boolean classify(Throwable failure, boolean summary) {
        boolean translated = false;
        for (int depth = 0; failure != null && depth < 8; depth++, failure = failure.getCause()) {
            if (failure instanceof CancellationException || failure instanceof java.io.IOException
                    || failure instanceof InterruptedException) return false;
            if (failure instanceof WebClientResponseException web) {
                return eligible(web.getStatusCode().value()) && response(web.getResponseBodyAsString());
            }
            if (failure instanceof RestClientResponseException rest) {
                return eligible(rest.getStatusCode().value()) && response(rest.getResponseBodyAsString());
            }
            if (failure instanceof OpenAIServiceException sdk) {
                return eligible(sdk.statusCode()) && (code(sdk.code().orElse("")) || explicit(sdk.getMessage()));
            }
            if (!summary || failure.getMessage() == null) continue;
            String text = failure.getMessage().strip();
            if (text.matches("(?is)^(?:http(?: status)?[ :]+)?(?:5\\d\\d|429|401|403)\\b.*")) return false;
            translated |= response(text.replaceFirst("^(?:400|413|422)\\s*-\\s*", ""));
        }
        return translated;
    }

    private static boolean eligible(int status) {
        return status == 400 || status == 413 || status == 422;
    }

    private static boolean code(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "context_length_exceeded", "context_window_exceeded", "prompt_too_long", "input_too_long" -> true;
            default -> false;
        };
    }

    private static boolean response(String body) {
        if (body == null || !body.stripLeading().startsWith("{")) return explicit(body);
        try {
            var root = JSON.readTree(body);
            var error = root.has("error") ? root.path("error") : root;
            return code(error.path("code").asString("")) || code(error.path("type").asString(""))
                    || explicit(error.path("message").asString(""));
        } catch (RuntimeException malformed) {
            return false;
        }
    }

    private static final String TOO_LONG = "(?:(?:prompt|input)(?: is)? too long|输入过长)";
    private static final String EXCEEDED = "(?:context (?:length|window) exceeded|上下文长度 ?(?:超限|超过限制))";
    private static final String ACTUAL = "(?<actual>[1-9]\\d{0,8})";
    private static final String LIMIT = "(?<limit>[1-9]\\d{0,8})";
    // 仅在数值比较后接受缩短请求的建议，不用任意尾串吞掉参数错误或输入回显。
    private static final String END = "[.!。]?(?: please (?:reduce (?:the )?token count"
            + "|(?:reduce|shorten) (?:the length of )?(?:(?:the|your) )?"
            + "(?:messages|prompt|input|request)(?: or (?:completion|tools|functions))?)[.!]?)?";
    private static final Pattern[] COMPARISONS = {
            Pattern.compile("(?:" + TOO_LONG + "|" + EXCEEDED + ")[:：] *" + ACTUAL
                    + "(?: tokens)? *> *" + LIMIT + "(?: tokens)?(?: maximum)?" + END),
            Pattern.compile("(?:this model's )?maximum context length is " + LIMIT + " tokens[.]? "
                    + "(?:however, )?(?:you requested|your messages resulted in) " + ACTUAL + " tokens"
                    + "(?: \\(\\d+ in (?:the )?messages, \\d+ in (?:the )?completion\\))?" + END),
            Pattern.compile("(?:the )?input token count \\(" + ACTUAL
                    + "\\) exceeds the maximum number of tokens allowed \\(" + LIMIT + "\\)" + END),
            Pattern.compile("(?:the )?(?:input|prompt) length (?:of )?" + ACTUAL + "(?: tokens)? exceeds "
                    + "(?:the )?maximum context length (?:of )?" + LIMIT + "(?: tokens)?" + END)
    };

    private static boolean explicit(String message) {
        if (message == null) return false;
        String text = message.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        for (Pattern pattern : COMPARISONS) {
            var match = pattern.matcher(text);
            if (match.matches()) {
                return Integer.parseInt(match.group("actual")) > Integer.parseInt(match.group("limit"));
            }
        }
        return code(text) || text.matches("(?:" + TOO_LONG + "(?: for model|[:：])?|" + EXCEEDED + ")[.!。]?")
                || text.matches("(?:" + TOO_LONG + "|" + EXCEEDED + ")[:：] *" + ACTUAL + "(?: tokens)?[.!。]?");
    }
}
