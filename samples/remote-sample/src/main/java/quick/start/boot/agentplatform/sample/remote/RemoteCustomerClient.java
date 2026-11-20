package quick.start.boot.agentplatform.sample.remote;

import java.util.Map;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.RestClient;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

public final class RemoteCustomerClient {

    private static final String CUSTOMER_PATH = "/customers/{id}";

    private final RestClient client;

    public RemoteCustomerClient(RestClient client) {
        this.client = client;
    }

    @Tool(name = RemoteToolCatalog.CUSTOMER_QUERY, description = "查询既有系统客户摘要，只返回演示字段")
    public Map<String, Object> query(@ToolParam(description = "客户编号") String customerId) {
        if (customerId == null || customerId.isBlank()) {
            throw new IllegalArgumentException("customerId 不能为空");
        }
        var result = client.get()
            .uri(uri -> uri.path(CUSTOMER_PATH).build(customerId))
            .retrieve()
            .onStatus(HttpStatusCode::isError, (request, response) -> {
                throw new IllegalStateException("远程客户系统返回 HTTP " + response.getStatusCode().value());
            })
            .body(new org.springframework.core.ParameterizedTypeReference<Map<String, Object>>() {
            });
        if (result == null || !customerId.equals(result.get("customerId"))) {
            throw new IllegalStateException("远程客户响应无效");
        }
        return result;
    }

}
