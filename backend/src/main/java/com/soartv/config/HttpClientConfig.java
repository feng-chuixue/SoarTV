package com.soartv.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class HttpClientConfig {

    /**
     * 统一出网客户端。
     *
     * <p>必须显式跟随重定向：Gitee 的 raw 地址现在会先回 302 跳到
     * raw.giteeusercontent.com，JDK HttpClient 默认不跟随，热更新的
     * manifest / zip 都会拿到一个空的重定向页，表现为「检查更新失败」
     * 或「更新包为空或损坏」——用户点了更新却毫无变化。
     */
    @Bean
    public RestClient restClient(RestClient.Builder builder) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.ALWAYS)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMinutes(5));
        return builder.requestFactory(factory).build();
    }
}
