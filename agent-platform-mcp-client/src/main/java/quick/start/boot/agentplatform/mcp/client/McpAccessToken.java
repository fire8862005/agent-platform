package quick.start.boot.agentplatform.mcp.client;

import java.net.http.HttpRequest;
import java.time.Instant;
import org.springframework.util.Assert;

/** 面向 MCP 服务的 token；业务凭据由服务端另行委托。 */
public final class McpAccessToken {

    private final String value;

    private final Instant expiresAt;

    public McpAccessToken(String value, Instant expiresAt) {
        Assert.isTrue(value != null && value.matches("[A-Za-z0-9._~+/-]+=*"), "Invalid MCP bearer token");
        Assert.notNull(expiresAt, "MCP token expiry is required");
        this.value = value;
        this.expiresAt = expiresAt;
        ensureValid();
    }

    void ensureValid() {
        Assert.state(expiresAt.isAfter(Instant.now()), "MCP access token expired");
    }

    void authorize(HttpRequest.Builder request) {
        ensureValid();
        request.setHeader("Authorization", "Bearer " + value);
    }

    @Override
    public String toString() {
        return "McpAccessToken[REDACTED]";
    }

}
