package quick.start.boot.agentplatform.sample.ruoyi;

import com.fasterxml.jackson.databind.JsonNode;
import quick.start.boot.agentplatform.mcp.BusinessCredentials;
import java.net.URI;
import java.util.function.Function;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriBuilder;

/** RuoYi REST 的唯一出站边界；业务工具不直接处理 HTTP 错误或响应信封。 */
public final class RuoyiApiClient {

    private final RestClient client;

    public RuoyiApiClient(RestClient client) {
        this.client = client;
    }

    public JsonNode get(BusinessCredentials credentials, String path, Object... uriVariables) {
        return data(authenticate(client.get().uri(path, uriVariables), credentials));
    }

    public JsonNode get(BusinessCredentials credentials, Function<UriBuilder, URI> uriFactory) {
        return data(authenticate(client.get().uri(uriFactory), credentials));
    }

    private RestClient.RequestHeadersSpec<?> authenticate(RestClient.RequestHeadersSpec<?> request,
            BusinessCredentials credentials) {
        return request.headers(credentials::applyTo);
    }

    private JsonNode data(RestClient.RequestHeadersSpec<?> request) {
        JsonNode response;
        try {
            response = request.retrieve().onStatus(status -> !status.is2xxSuccessful(), (req, res) -> {
                throw new IllegalStateException("RuoYi HTTP request failed: status=" + res.getStatusCode().value());
            }).body(JsonNode.class);
        }
        catch (RestClientException error) {
            throw new IllegalStateException("RuoYi API unavailable or response invalid", error);
        }
        if (response == null || response.path("code").asInt(-1) != 200) {
            // RuoYi 可能在 HTTP 200 中返回业务失败；不把下游 msg、响应体或凭据交给模型。
            int code = response == null ? -1 : response.path("code").asInt(-1);
            throw new IllegalStateException("RuoYi business request failed: code=" + code);
        }
        return response.path("data");
    }

}
