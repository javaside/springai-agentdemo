package io.github.javaside.springai.codetui.agent.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 钉住「SDK client 与 SDK core 同版」——spring-ai-bom 不管理 {@code *-client-okhttp} 这两个 artifact，
 * 版本写死在本模块 pom 里；错配编译期完全看不出来，运行期才以 NoSuchMethodError 炸
 * （2026-09-20 升 2.0.1 实测，见 pom 注释）。升级 spring-ai 后只要忘了同步，这里先红。
 *
 * <p>读的是 jar manifest 的 {@code Implementation-Version}（openai-java / anthropic-java 两个 SDK 都带），
 * 所以只在「依赖以 jar 形式进 classpath」时有效——Maven 与 IDE 的 JUnit 运行器都是。
 */
class SdkClientVersionPinTest {

    @Test
    void anthropicOkhttpClientMatchesCore() {
        assertEquals(implVersion(com.anthropic.core.Timeout.class),
                implVersion(com.anthropic.client.okhttp.AnthropicOkHttpClient.class),
                "anthropic-java-client-okhttp 必须与 spring-ai 传入的 anthropic-java-core 同版（错配=运行期 NoSuchMethodError）");
    }

    @Test
    void openAiOkhttpClientMatchesCore() {
        assertEquals(implVersion(com.openai.core.http.HttpClient.class),
                implVersion(com.openai.client.okhttp.OpenAIOkHttpClient.class),
                "openai-java-client-okhttp 必须与 spring-ai 传入的 openai-java-core 同版（错配=运行期 NoSuchMethodError）");
    }

    private static String implVersion(Class<?> type) {
        String version = type.getPackage().getImplementationVersion();
        assertNotNull(version, type.getName() + " 所在 jar 的 manifest 缺 Implementation-Version，无法核对版本");
        return version;
    }
}
