package io.github.javaside.springai.codetui.agent.mcp;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** 仅使用显式向量配置。禁止回显请求、响应正文、鉴权头、端点或下游异常。 */
final class ToolEmbeddingModel implements EmbeddingModel {
    static final class Unavailable extends RuntimeException {
        Unavailable(String reason) { super(reason); }
    }
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final String provider, model, key;
    private final URI url;
    private final Duration timeout;
    private final HttpClient client;
    private final boolean ollama;
    private volatile int dimension;
    private final AtomicLong hits = new AtomicLong();
    private final Map<String,float[]> cache = Collections.synchronizedMap(new LinkedHashMap<>(128, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,float[]> eldest) { return size() > 1024; }
    });

    ToolEmbeddingModel(Map<String,String> env) {
        provider = env.getOrDefault("CODETUI_EMBEDDING_PROVIDER", "").strip();
        ollama = provider.equals("ollama");
        if (!ollama && !provider.equals("openai-compatible")) throw new IllegalArgumentException("请指定 Embedding Provider：ollama 或 openai-compatible");
        model = env.getOrDefault("CODETUI_EMBEDDING_MODEL", "").strip();
        if (model.isEmpty()) throw new IllegalArgumentException("需要 CODETUI_EMBEDDING_MODEL");
        key = env.getOrDefault("CODETUI_EMBEDDING_API_KEY", "").strip();
        String base = env.getOrDefault("CODETUI_EMBEDDING_BASE_URL", ollama ? "http://127.0.0.1:11434" : "").strip();
        try {
            URI uri = URI.create(base);
            boolean local = "http".equals(uri.getScheme()) && Set.of("127.0.0.1", "localhost", "[::1]").contains(uri.getHost());
            if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                    || (!local && !"https".equals(uri.getScheme()))) throw new IllegalArgumentException();
            url = URI.create(base.replaceFirst("/+$", "") + (ollama ? "/api/embed" : "/embeddings"));
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("Embedding 地址须为 HTTPS 或本机 HTTP，不能含凭据、查询串或片段");
        }
        try {
            int seconds = Integer.parseInt(env.getOrDefault("CODETUI_EMBEDDING_TIMEOUT_SECONDS", "15"));
            if (seconds < 1 || seconds > 120) throw new NumberFormatException();
            timeout = Duration.ofSeconds(seconds);
        } catch (NumberFormatException e) { throw new IllegalArgumentException("Embedding 超时须为 1–120 秒"); }
        client = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    String label() { return provider + " · 缓存命中 " + hits.get(); }
    @Override public int dimensions() { return dimension; }
    @Override public float[] embed(Document doc) { return embed(Objects.requireNonNull(doc.getText())); }
    @Override public float[] embed(String text) {
        float[] cached = cache.get(text);
        if (cached != null) { hits.incrementAndGet(); return cached.clone(); }
        return fetch(List.of(text))[0];
    }
    @Override public EmbeddingResponse call(EmbeddingRequest request) {
        List<Embedding> result = new ArrayList<>();
        for (String text : request.getInstructions()) result.add(new Embedding(embed(text), result.size()));
        return new EmbeddingResponse(result);
    }
    void preload(List<String> texts) {
        var missing = texts.stream().distinct().filter(t -> !cache.containsKey(t)).toList();
        for (int i = 0; i < missing.size(); i += 10) fetch(missing.subList(i, Math.min(i + 10, missing.size())));
    }

    // SimpleVectorStore 同步逐条调用 embed，整个批次和查询共享一次截止时间。
    private final ThreadLocal<Long> deadline = new ThreadLocal<>();
    <T> T withinBudget(java.util.function.Supplier<T> action) {
        deadline.set(System.nanoTime() + timeout.toNanos());
        try { return action.get(); }
        finally { deadline.remove(); }
    }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> body = HttpResponse.BodySubscribers.ofByteArray();
        private java.util.concurrent.Flow.Subscription subscription;
        private long remaining = 4L * 1024 * 1024;
        public java.util.concurrent.CompletionStage<byte[]> getBody() { return body.getBody(); }
        public void onSubscribe(java.util.concurrent.Flow.Subscription s) { subscription = s; body.onSubscribe(s); }
        public void onNext(List<java.nio.ByteBuffer> buffers) {
            for (var buffer : buffers) remaining -= buffer.remaining();
            if (remaining < 0) {
                subscription.cancel();
                body.onError(new IOException("Embedding 响应过大"));
            } else body.onNext(buffers);
        }
        public void onError(Throwable failure) { body.onError(failure); }
        public void onComplete() { body.onComplete(); }
    }

    private float[][] fetch(List<String> texts) {
        try {
            var builder = HttpRequest.newBuilder(url).timeout(timeout).header("Content-Type", "application/json");
            if (!key.isEmpty()) builder.header("Authorization", "Bearer " + key);
            var body = JSON.writeValueAsBytes(Map.of("model", model, "input", texts));
            Long end = deadline.get();
            long remaining = end == null ? timeout.toNanos() : end - System.nanoTime();
            if (remaining <= 0) throw new Unavailable("请求超时");
            var pending = client.sendAsync(builder.POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(),
                    info -> new LimitedBody());
            HttpResponse<byte[]> response;
            try {
                response = pending.get(remaining, java.util.concurrent.TimeUnit.NANOSECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                throw new Unavailable("请求超时");
            } catch (java.util.concurrent.ExecutionException e) {
                throw new Unavailable(e.getCause() instanceof HttpTimeoutException ? "请求超时" : "连接失败或响应过大");
            } finally { pending.cancel(true); }
            if (response.statusCode() != 200) throw new Unavailable("HTTP " + response.statusCode());
            var rows = JSON.readTree(response.body()).path(ollama ? "embeddings" : "data");
            if (!rows.isArray() || rows.size() != texts.size()) throw new Unavailable("向量数量异常");
            float[][] result = new float[texts.size()][];
            int width = 0;
            for (int i = 0; i < rows.size(); i++) {
                JsonNode row = rows.get(i);
                int position = ollama ? i : row.path("index").asInt(-1);
                var values = ollama ? row : row.path("embedding");
                if (position < 0 || position >= result.length || result[position] != null || !values.isArray()
                        || values.isEmpty() || (width != 0 && width != values.size())) throw new Unavailable("向量格式异常");
                width = values.size();
                float[] vector = new float[width];
                double norm = 0;
                for (int j = 0; j < width; j++) {
                    if (!values.get(j).isNumber()) throw new Unavailable("向量值异常");
                    vector[j] = (float) values.get(j).asDouble();
                    norm += (double) vector[j] * vector[j];
                }
                if (!(norm > 0) || !Double.isFinite(norm)) throw new Unavailable("向量值异常");
                result[position] = vector;
            }
            synchronized (this) {
                if (dimension != 0 && dimension != width) throw new Unavailable("向量维度变化");
                dimension = width;
            }
            for (int i = 0; i < texts.size(); i++) cache.put(texts.get(i), result[i].clone());
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unavailable("已取消");
        } catch (Unavailable e) { throw e; }
        catch (RuntimeException e) { throw new Unavailable("响应格式异常"); }
    }
}
