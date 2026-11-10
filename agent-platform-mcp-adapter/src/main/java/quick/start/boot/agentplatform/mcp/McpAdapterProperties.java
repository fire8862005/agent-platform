package quick.start.boot.agentplatform.mcp;

import java.net.URI;
import java.nio.file.Path;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.Assert;

@ConfigurationProperties("agent.platform.mcp.adapter")
public record McpAdapterProperties(Mode mode, String resource,
        @DefaultValue("Authorization") Set<String> allowedHeaders, Path delegationsFile, URI issuer, String audience,
        URI brokerUri, String brokerToken) {
    public enum Mode {

        LOCAL, PRODUCTION, CUSTOM

    }

    public McpAdapterProperties {
        Assert.notNull(mode, "MCP adapter mode must be explicitly selected");
        Assert.hasText(resource, "Business resource is required");
        allowedHeaders = Set.copyOf(allowedHeaders);
        if (mode == Mode.LOCAL) {
            Assert.notNull(delegationsFile, "Local delegation file is required");
        }
        else if (mode == Mode.PRODUCTION) {
            requireHttps(issuer);
            Assert.hasText(audience, "MCP JWT audience is required");
        }
    }

    static void requireHttps(URI uri) {
        Assert.isTrue(
                uri != null && "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                        && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null,
                "Production identity and credential endpoints require HTTPS without userinfo, query or fragment");
    }

    @Override
    public String toString() {
        return "McpAdapterProperties[mode=" + mode + ", credentials=REDACTED]";
    }
}
