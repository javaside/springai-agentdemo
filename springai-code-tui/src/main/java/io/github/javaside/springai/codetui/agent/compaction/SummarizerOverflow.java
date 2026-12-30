package io.github.javaside.springai.codetui.agent.compaction;

import com.openai.errors.OpenAIServiceException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import tools.jackson.databind.ObjectMapper;

import java.util.Locale;
import java.util.concurrent.CancellationException;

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

    private static boolean explicit(String message) {
        if (message == null) return false;
        String text = message.strip().toLowerCase(Locale.ROOT);
        // 整句匹配，避免把参数错误中回显的输入或孤立的 requested 当成超限。
        String comparison = "[:：] *\\d+(?: tokens)?(?: *> *\\d+(?: tokens)?(?: maximum)?)?";
        return code(text)
                || text.matches("(?:(?:prompt|input)(?: is)? too long|输入过长)(?: for model|[:：]|" + comparison + ")?[.!。]?")
                || text.matches("(?:context (?:length|window) exceeded|上下文长度 ?(?:超限|超过限制))"
                        + "(?:" + comparison + ")?[.!。]?")
                || text.matches("(?:this model's )?maximum context length is \\d+ tokens[.]?"
                        + "(?: (?:however, )?(?:you requested|your messages resulted in) \\d+ tokens"
                        + "(?: \\(\\d+ in (?:the )?messages, \\d+ in (?:the )?completion\\))?[.]?"
                        + "(?: please reduce the length of the messages(?: or completion)?[.]?)?)?")
                || text.matches("(?:the )?input token count \\(\\d+\\) exceeds the maximum number of tokens allowed \\(\\d+\\)[.]?")
                || text.matches("(?:the )?(?:input|prompt) length (?:of )?\\d+(?: tokens)? exceeds "
                        + "(?:the )?maximum context length (?:of )?\\d+(?: tokens)?[.]?");
    }
}
