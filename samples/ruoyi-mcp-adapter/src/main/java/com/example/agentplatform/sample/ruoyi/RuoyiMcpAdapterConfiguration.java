package com.example.agentplatform.sample.ruoyi;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.Assert;
import org.springframework.web.client.RestClient;

/** 组装 RuoYi HTTP 客户端和 MCP 工具；连接配置只在适配服务边界解析一次。 */
@Configuration(proxyBeanMethods = false)
public class RuoyiMcpAdapterConfiguration {

    @Bean
    RuoyiApiClient ruoyiApiClient(RestClient.Builder builder, @Value("${sample.ruoyi.base-url}") URI baseUrl,
            @Value("${sample.ruoyi.authorization}") String authorization,
            @Value("${sample.ruoyi.client-id:}") String clientId) {
        Assert.isTrue(
                ("http".equals(baseUrl.getScheme()) || "https".equals(baseUrl.getScheme())) && baseUrl.getHost() != null
                        && baseUrl.getUserInfo() == null && baseUrl.getQuery() == null && baseUrl.getFragment() == null,
                "sample.ruoyi.base-url must be an HTTP(S) service base URL");
        Assert.hasText(authorization, "sample.ruoyi.authorization is required");
        var transport = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
        var requests = new JdkClientHttpRequestFactory(transport);
        requests.setReadTimeout(Duration.ofSeconds(5));
        var client = builder.baseUrl(baseUrl.toString())
            .requestFactory(requests)
            .defaultHeader(HttpHeaders.AUTHORIZATION, authorization);
        if (!clientId.isBlank()) {
            client.defaultHeader("clientid", clientId);
        }
        return new RuoyiApiClient(client.build());
    }

    @Bean
    RuoyiDepartmentTools ruoyiDepartmentTools(RuoyiApiClient client) {
        return new RuoyiDepartmentTools(client);
    }

    @Bean
    ToolCallbackProvider ruoyiTools(RuoyiDepartmentTools tools) {
        return MethodToolCallbackProvider.builder().toolObjects(tools).build();
    }

}
