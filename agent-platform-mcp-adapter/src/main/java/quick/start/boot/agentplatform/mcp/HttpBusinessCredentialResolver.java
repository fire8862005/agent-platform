package quick.start.boot.agentplatform.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.Set;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.util.Assert;
import org.springframework.web.client.RestClient;

/** 固定目标的服务端凭据 broker；不把 MCP bearer token 转发给业务系统。 */
public final class HttpBusinessCredentialResolver implements BusinessCredentialResolver {

    private final RestClient broker;

    private final String resource;

    private final Set<String> allowedHeaders;

    public HttpBusinessCredentialResolver(RestClient broker, String resource, Set<String> allowedHeaders) {
        this.broker = broker;
        this.resource = resource;
        this.allowedHeaders = Set.copyOf(allowedHeaders);
    }

    @Override
    public BusinessCredentials resolve(Authentication authentication) {
        try {
            Assert.isTrue(authentication instanceof JwtAuthenticationToken && authentication.isAuthenticated(),
                    "Verified JWT identity is required");
            var jwt = ((JwtAuthenticationToken) authentication).getToken();
            String issuer = jwt.getIssuer().toString();
            String subject = jwt.getSubject();
            Assert.hasText(subject, "JWT subject is required");
            JsonNode response = broker.post()
                .body(Map.of("issuer", issuer, "subject", subject, "resource", resource))
                .retrieve()
                .onStatus(status -> !status.is2xxSuccessful(), (request, reply) -> {
                    throw new IllegalStateException("Credential broker request failed");
                })
                .body(JsonNode.class);
            Assert.isTrue(
                    response != null && issuer.equals(response.path("issuer").asText())
                            && subject.equals(response.path("subject").asText())
                            && resource.equals(response.path("resource").asText()),
                    "Business delegation identity mismatch");
            return CredentialResponse.credentials(response, allowedHeaders);
        }
        catch (Exception error) {
            // broker 的响应、URL、认证头和原始异常都不能进入 MCP/模型错误。
            throw new IllegalStateException("Business delegation unavailable or invalid");
        }
    }

}
