package io.github.javaside.springai.codetui.agent.compaction;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.concurrent.CancellationException;

/** 仅供文本摘要使用。进程内只保留指纹，不保留提示、响应或异常。 */
public final class SummaryAttemptGuard {
    private final LinkedHashSet<String> rejected = new LinkedHashSet<>();

    public ChatModel wrap(String sessionId, String provider, String modelId, long capacity, ChatModel delegate) {
        return prompt -> {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException("摘要已取消");
            var key = fingerprint(sessionId, provider, modelId, capacity, prompt);
            synchronized (rejected) {
                if (rejected.contains(key)) throw new Failure("摘要输入已超限，跳过相同请求");
            }
            try {
                return delegate.call(prompt);
            } catch (CancellationException e) {
                throw e;
            } catch (RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) throw new CancellationException("摘要已取消");
                if (!SummarizerOverflow.isOverflow(e)) throw e;
                synchronized (rejected) {
                    rejected.add(key);
                    if (rejected.size() > 128) rejected.remove(rejected.iterator().next());
                }
                throw new Failure("摘要输入超限，请切换更大窗口的模型或新建会话");
            }
        };
    }

    static final class Failure extends RuntimeException {
        Failure(String message) { super(message); }
    }

    private static String fingerprint(String session, String provider, String model, long capacity, Prompt prompt) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        fields(digest, session, provider, model, capacity);
        var options = prompt.getOptions();
        if (options != null) {
            fields(digest, options.getClass().getName(), options.getModel(), options.getMaxTokens(),
                    options.getTemperature(), options.getTopP(), options.getTopK(), options.getFrequencyPenalty(),
                    options.getPresencePenalty());
            var stops = options.getStopSequences();
            fields(digest, stops == null ? -1 : stops.size());
            if (stops != null) stops.forEach(stop -> fields(digest, stop));
        }
        prompt.getInstructions().forEach(message -> fields(digest, message.getMessageType(), message.getText()));
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void fields(MessageDigest digest, Object... values) {
        for (Object value : values) {
            String text = String.valueOf(value);
            digest.update(((value == null ? -1 : text.length()) + ":").getBytes(StandardCharsets.UTF_8));
            digest.update(text.getBytes(StandardCharsets.UTF_8));
        }
    }
}
