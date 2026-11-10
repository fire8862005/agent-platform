package quick.start.boot.agentplatform.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.util.Assert;
import org.springframework.web.client.RestClient;

/** 固定目标的服务端凭据 broker；不把 MCP bearer token 转发给业务系统。 */
public final class HttpBusinessCredentialResolver implements BusinessCredentialResolver {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(HttpBusinessCredentialResolver.class);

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
        String id = UUID.randomUUID().toString();
        long started = System.nanoTime();
        Stage stage = Stage.IDENTITY;
        log.info("agent.mcp.delegation.start delegationId={}", id);
        try {
            var jwt = identity(authentication);
            String issuer = jwt.getIssuer().toString();
            String subject = jwt.getSubject();
            stage = Stage.REQUEST;
            JsonNode response = request(issuer, subject);
            stage = Stage.RESPONSE;
            validateResponse(response, issuer, subject);
            stage = Stage.CREDENTIALS;
            var credentials = CredentialResponse.credentials(response, allowedHeaders);
            completed(id, started, stage, null);
            return credentials;
        }
        catch (Exception error) {
            completed(id, started, stage, DelegationFailureDetails.snapshot(stage.fallback, error));
            throw new IllegalStateException("Business delegation unavailable or invalid: delegationId=" + id);
        }
    }

    private org.springframework.security.oauth2.jwt.Jwt identity(Authentication authentication) {
        Assert.isTrue(authentication instanceof JwtAuthenticationToken && authentication.isAuthenticated(),
                "Verified JWT identity is required");
        var jwt = ((JwtAuthenticationToken) authentication).getToken();
        Assert.notNull(jwt.getIssuer(), "JWT issuer is required");
        Assert.hasText(jwt.getSubject(), "JWT subject is required");
        return jwt;
    }

    private JsonNode request(String issuer, String subject) {
        return broker.post()
            .body(Map.of("issuer", issuer, "subject", subject, "resource", resource))
            .retrieve()
            .onStatus(status -> !status.is2xxSuccessful(), (request, reply) -> {
                throw new DelegationFailureDetails.HttpFailure(reply.getStatusCode().value());
            })
            .body(JsonNode.class);
    }

    private void validateResponse(JsonNode response, String issuer, String subject) {
        Assert.isTrue(response != null && response.isObject(), "Credential broker response is required");
        if (!issuer.equals(response.path("issuer").asText()) || !subject.equals(response.path("subject").asText())
                || !resource.equals(response.path("resource").asText())) {
            throw new DelegationFailureDetails.IdentityMismatch();
        }
    }

    private void completed(String id, long started, Stage stage, DelegationFailureDetails failure) {
        long elapsed = Math.max(0, System.nanoTime() - started);
        if (failure == null) {
            log.info("agent.mcp.delegation.end delegationId={} stage={} outcome=succeeded durationMs={} durationNs={}",
                    id, stage, elapsed / 1_000_000, elapsed);
        }
        else {
            log.warn(
                    "agent.mcp.delegation.end delegationId={} stage={} outcome=failed durationMs={} durationNs={} category={} httpStatus={} errorType={} rootCauseType={}",
                    id, stage, elapsed / 1_000_000, elapsed, failure.category(), failure.httpStatus(),
                    failure.errorType(), failure.rootCauseType());
        }
    }

    private enum Stage {

        IDENTITY("IDENTITY"), REQUEST("INVALID_RESPONSE"), RESPONSE("INVALID_RESPONSE"),
        CREDENTIALS("INVALID_CREDENTIALS");

        private final String fallback;

        Stage(String fallback) {
            this.fallback = fallback;
        }

    }

}
