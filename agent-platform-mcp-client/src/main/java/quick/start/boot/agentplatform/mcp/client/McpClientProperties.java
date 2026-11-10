package quick.start.boot.agentplatform.mcp.client;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.Assert;

/** 可信部署定义连接与最大工具范围，不从模型或 HTTP 请求体解析。 */
@ConfigurationProperties("agent.platform.mcp.client")
public record McpClientProperties(Map<String, Connection> connections) {
    public McpClientProperties {
        connections = Map.copyOf(connections == null ? Map.of() : connections);
        connections.keySet()
            .forEach(name -> Assert.isTrue(name.matches("[A-Za-z][A-Za-z0-9_-]{0,31}") && !name.contains("__"),
                    "Invalid MCP connection name"));
    }

    public record Connection(URI baseUrl, @DefaultValue("/mcp") String endpoint,
            @DefaultValue("5s") Duration connectTimeout, @DefaultValue("10s") Duration requestTimeout,
            Set<String> tools, @DefaultValue Set<String> metadataKeys) {
        public Connection {
            Assert.notNull(baseUrl, "MCP base URL is required");
            boolean loopback = Set.of("localhost", "127.0.0.1", "[::1]", "::1")
                .contains(baseUrl.getHost() == null ? "" : baseUrl.getHost());
            Assert.isTrue(("https".equals(baseUrl.getScheme()) || "http".equals(baseUrl.getScheme()) && loopback)
                    && baseUrl.getHost() != null && baseUrl.getUserInfo() == null && baseUrl.getQuery() == null
                    && baseUrl.getFragment() == null && (baseUrl.getPath().isEmpty() || "/".equals(baseUrl.getPath())),
                    "MCP requires an HTTPS origin or local loopback HTTP origin");
            Assert.isTrue(
                    endpoint != null && endpoint.startsWith("/") && !endpoint.startsWith("//")
                            && !endpoint.contains("?") && !endpoint.contains("#") && !endpoint.contains("\\"),
                    "Invalid MCP endpoint path");
            positive(connectTimeout);
            positive(requestTimeout);
            Assert.notEmpty(tools, "Explicit MCP tool allowlist is required");
            tools = Set.copyOf(tools);
            tools.forEach(tool -> Assert.hasText(tool, "MCP tool names must not be blank"));
            metadataKeys = Set.copyOf(metadataKeys == null ? Set.of() : metadataKeys);
        }

        private static void positive(Duration duration) {
            Assert.isTrue(duration != null && !duration.isNegative() && !duration.isZero(),
                    "MCP timeouts must be positive");
        }
    }
}
