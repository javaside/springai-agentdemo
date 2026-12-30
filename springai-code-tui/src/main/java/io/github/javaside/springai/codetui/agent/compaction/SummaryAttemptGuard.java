package io.github.javaside.springai.codetui.agent.compaction;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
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
    // DeepSeek 包装器的 thinkingConfig 没有公共 getter；请求序列化注解也可能隐藏本地配置。
    private static final JsonMapper OPTIONS = JsonMapper.builder()
            .disable(MapperFeature.USE_ANNOTATIONS)
            .visibility(PropertyAccessor.ALL, JsonAutoDetect.Visibility.NONE)
            .visibility(PropertyAccessor.FIELD, JsonAutoDetect.Visibility.ANY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();
    // Jackson 3 内建 Java 时间类型支持。仍读取全部字段，不能退回仅公共 getter 的不完整指纹。
    private static final tools.jackson.databind.json.JsonMapper FALLBACK = tools.jackson.databind.json.JsonMapper.builder()
            .disable(tools.jackson.databind.MapperFeature.USE_ANNOTATIONS)
            .changeDefaultVisibility(v -> v.withVisibility(PropertyAccessor.ALL, JsonAutoDetect.Visibility.NONE)
                    .withVisibility(PropertyAccessor.FIELD, JsonAutoDetect.Visibility.ANY))
            .enable(tools.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS,
                    tools.jackson.databind.SerializationFeature.FAIL_ON_EMPTY_BEANS)
            .build();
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
                    if (key != null) rejected.add(key);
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
            try {
                fields(digest, OPTIONS.writeValueAsString(options));
            } catch (JsonProcessingException | RuntimeException unsupported) {
                try {
                    fields(digest, "jackson3", FALLBACK.writeValueAsString(options));
                } catch (RuntimeException opaque) {
                    // 无法确认配置相同就不去重，也不记录可能含敏感信息的序列化异常。
                    return null;
                }
            }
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
