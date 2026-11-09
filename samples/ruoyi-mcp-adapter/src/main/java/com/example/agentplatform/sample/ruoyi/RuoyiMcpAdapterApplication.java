package com.example.agentplatform.sample.ruoyi;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.Assert;
import org.springframework.web.client.RestClient;

/** 独立部署的业务协议适配；RuoYi 保留自己的认证、权限和数据范围检查。 */
@SpringBootApplication
public class RuoyiMcpAdapterApplication {

    public static void main(String[] args) {
        SpringApplication.run(RuoyiMcpAdapterApplication.class, args);
    }

    @Bean
    RuoyiDepartmentTools ruoyiDepartmentTools(RestClient.Builder builder,
            @Value("${sample.ruoyi.base-url}") URI baseUrl,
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
        return new RuoyiDepartmentTools(client.build());
    }

    @Bean
    ToolCallbackProvider ruoyiTools(RuoyiDepartmentTools tools) {
        return MethodToolCallbackProvider.builder().toolObjects(tools).build();
    }

}
