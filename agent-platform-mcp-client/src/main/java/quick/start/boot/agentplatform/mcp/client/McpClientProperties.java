package quick.start.boot.agentplatform.mcp.client;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.util.Assert;

/** 可信部署定义连接与最大工具范围，不从模型或 HTTP 请求体解析。 */
@ConfigurationProperties(prefix = "agent.platform.mcp.client", ignoreUnknownFields = false)
public record McpClientProperties(boolean enabled, Map<String, Connection> connections) {
    @ConstructorBinding
    public McpClientProperties {
        connections = Map.copyOf(connections == null ? Map.of() : connections);
        connections.keySet()
            .forEach(name -> Assert.isTrue(name.matches("[A-Za-z][A-Za-z0-9_-]{0,31}") && !name.contains("__"),
                    "Invalid MCP connection name"));
    }

    public McpClientProperties(Map<String, Connection> connections) {
        this(true, connections);
    }

    public record Connection(URI baseUrl, @DefaultValue("/mcp") String endpoint,
            @DefaultValue("5s") Duration connectTimeout, @DefaultValue("10s") Duration requestTimeout,
            Set<String> tools, @DefaultValue Set<String> metadataKeys,
            @DefaultValue("streamable-http") String transport, @DefaultValue("bearer") String authentication) {
        @ConstructorBinding
        public Connection {
            positive(connectTimeout);
            positive(requestTimeout);
            Assert.notEmpty(tools, "Explicit MCP tool allowlist is required");
            tools = Set.copyOf(tools);
            tools.forEach(tool -> Assert.hasText(tool, "MCP tool names must not be blank"));
            metadataKeys = Set.copyOf(metadataKeys == null ? Set.of() : metadataKeys);
        }

        public Connection(URI baseUrl, String endpoint, Duration connectTimeout, Duration requestTimeout,
                Set<String> tools, Set<String> metadataKeys) {
            this(baseUrl, endpoint, connectTimeout, requestTimeout, tools, metadataKeys, "streamable-http", "bearer");
        }

        private static void positive(Duration duration) {
            Assert.isTrue(duration != null && !duration.isNegative() && !duration.isZero(),
                    "MCP timeouts must be positive");
        }
    }
}
