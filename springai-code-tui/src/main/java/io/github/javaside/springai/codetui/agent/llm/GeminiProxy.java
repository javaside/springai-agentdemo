package io.github.javaside.springai.codetui.agent.llm;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;

/**
 * {@code GEMINI_PROXY} 的解析结果：{@code http(s)://[user:pass@]host:port}。
 *
 * <p><b>为什么只认 http/https</b>：OkHttp 的 {@link Proxy.Type} 只有 DIRECT/HTTP/SOCKS，google-genai SDK 的
 * ProxyOptions 同样只有 HTTP/SOCKS；本项目用不到 socks，配错类型时宁可构造期就报错，也不要静默按错类型去连。
 * {@code https://} 前缀一样按 HTTP 代理处理——代理对 HTTPS 目标走 CONNECT 隧道，与代理自身的 scheme 无关。
 *
 * <p>主机与端口都必须写明：缺端口时 {@code URI.getPort()} 是 -1，猜一个默认端口（80/443）只会把「配错了」
 * 推迟成一次连接超时，不如当场说清楚。
 *
 * <p>不读系统属性、不读 {@code HTTPS_PROXY} 环境变量：与本项目「配置只认显式环境变量」的口径一致。
 *
 * <p><b>密码不外露</b>：错误消息与 {@link #toString()} 只保留 {@code user:***@host:port}——配置错误会出现在
 * 终端、日志和 issue 截图里，回显密码等于把它贴到墙上。
 */
record GeminiProxy(Proxy proxy, String username, String password) {

    static Optional<GeminiProxy> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String display = redact(raw.trim());
        URI uri;
        try {
            uri = new URI(raw.trim());
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("GEMINI_PROXY 不是合法 URL：" + display, e);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("GEMINI_PROXY 只支持 http:// 或 https:// 前缀（socks 不支持）：" + display);
        }
        if (uri.getHost() == null || uri.getPort() == -1) {
            throw new IllegalArgumentException("GEMINI_PROXY 必须同时写明主机与端口，形如 http://host:port：" + display);
        }
        Proxy proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress(uri.getHost(), uri.getPort()));
        String userInfo = uri.getUserInfo();
        if (userInfo == null || userInfo.isEmpty()) {
            return Optional.of(new GeminiProxy(proxy, null, null));
        }
        int colon = userInfo.indexOf(':');
        String user = URLDecoder.decode(colon < 0 ? userInfo : userInfo.substring(0, colon), StandardCharsets.UTF_8);
        String pass = colon < 0 ? null : URLDecoder.decode(userInfo.substring(colon + 1), StandardCharsets.UTF_8);
        return Optional.of(new GeminiProxy(proxy, user, pass));
    }

    /** 把 {@code //user:pass@} 的凭据抹成 {@code //***@}；没有凭据原样返回。 */
    private static String redact(String url) {
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0) {
            return url;
        }
        int at = url.indexOf('@', schemeEnd + 3);
        int slash = url.indexOf('/', schemeEnd + 3);
        if (at < 0 || (slash >= 0 && slash < at)) {
            return url;
        }
        return url.substring(0, schemeEnd + 3) + "***@" + url.substring(at + 1);
    }

    @Override
    public String toString() {
        String where = proxy.address() instanceof InetSocketAddress a ? a.getHostString() + ":" + a.getPort() : "?";
        return "GeminiProxy[type=" + proxy.type() + ", " + (username == null ? "" : username + ":***@") + where + "]";
    }
}
