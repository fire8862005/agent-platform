package com.example.agentplatform.sample.remote;

import java.util.Map;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import java.time.Duration;

public final class RemoteCustomerClient {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);

    private static final Duration READ_TIMEOUT = Duration.ofSeconds(10);

    private static final String CUSTOMER_PATH = "/customers/{id}";

    private final RestClient client;

    public RemoteCustomerClient(String baseUrl) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT);
        factory.setReadTimeout(READ_TIMEOUT);
        this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    public Map<String, Object> query(String customerId) {
        if (customerId == null || customerId.isBlank()) {
            throw new com.example.agentplatform.core.ToolRejectedException("customerId 不能为空");
        }
        var result = client.get()
            .uri(uri -> uri.path(CUSTOMER_PATH).build(customerId))
            .retrieve()
            .body(new org.springframework.core.ParameterizedTypeReference<Map<String, Object>>() {
            });
        if (result == null || !customerId.equals(result.get(RemoteToolCatalog.CUSTOMER_ID.name()))) {
            throw new IllegalStateException("远程客户响应无效");
        }
        return result;
    }

}
