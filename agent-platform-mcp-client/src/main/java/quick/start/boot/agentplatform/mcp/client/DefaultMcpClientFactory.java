package quick.start.boot.agentplatform.mcp.client;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import org.springframework.util.Assert;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import quick.start.boot.agentplatform.springai.AgentPreparationContext;

/** 默认 Streamable HTTP / Bearer 接入；特殊传输和认证通过 McpClientFactory Bean 扩展。 */
public final class DefaultMcpClientFactory implements McpClientFactory {

    private final McpClientProperties properties;

    private final McpTokenResolver tokens;

    public DefaultMcpClientFactory(McpClientProperties properties, McpTokenResolver tokens) {
        this.properties = Objects.requireNonNull(properties, "properties");
        properties.connections().forEach(DefaultMcpClientFactory::validate);
        Assert.notNull(tokens, "Default MCP bearer authentication requires a McpTokenResolver; "
                + "provide a McpClientFactory Bean for other authentication");
        this.tokens = tokens;
    }

    @Override
    public McpSyncClient create(String name, ExecutionMetadata caller, AgentPreparationContext context) {
        var token = McpPreparationLogging.run(name, McpConnectionException.Stage.CREDENTIAL, context, () -> {
            var resolved = Objects.requireNonNull(tokens.resolve(name, caller), "MCP token resolver returned null");
            resolved.ensureValid();
            return resolved;
        });
        var connection = properties.connections().get(name);
        Duration remaining = context.remaining();
        Duration timeout = connection.requestTimeout().compareTo(remaining) <= 0 ? connection.requestTimeout()
                : remaining;
        var transport = HttpClientStreamableHttpTransport.builder(connection.baseUrl().toString())
            .endpoint(connection.endpoint())
            .openConnectionOnStartup(false)
            .clientBuilder(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER))
            .connectTimeout(connection.connectTimeout())
            .addHttpRequestCustomizer((request, method, uri, body, transportContext) -> {
                token.authorize(request);
                request.timeout(timeout);
            })
            .build();
        return McpClient.sync(transport).requestTimeout(timeout).build();
    }

    private static void validate(String name, McpClientProperties.Connection connection) {
        Assert.isTrue("streamable-http".equals(connection.transport()), "MCP connection " + name
                + ": default transport supports only streamable-http; provide a McpClientFactory Bean for other transports");
        Assert.isTrue("bearer".equals(connection.authentication()), "MCP connection " + name
                + ": default authentication supports only bearer; provide a McpClientFactory Bean for other authentication");
        validateOrigin(name, connection.baseUrl());
        validateEndpoint(name, connection.endpoint());
    }

    private static void validateOrigin(String name, URI baseUrl) {
        Assert.notNull(baseUrl, "MCP base URL is required for connection " + name);
        Assert.isTrue(
                secureScheme(baseUrl) && baseUrl.getHost() != null && baseUrl.getUserInfo() == null
                        && baseUrl.getQuery() == null && baseUrl.getFragment() == null
                        && (baseUrl.getPath().isEmpty() || "/".equals(baseUrl.getPath())),
                "MCP connection " + name + " requires an HTTPS origin or local loopback HTTP origin");
    }

    private static boolean secureScheme(URI baseUrl) {
        boolean loopback = Set.of("localhost", "127.0.0.1", "[::1]", "::1")
            .contains(baseUrl.getHost() == null ? "" : baseUrl.getHost());
        return "https".equals(baseUrl.getScheme()) || "http".equals(baseUrl.getScheme()) && loopback;
    }

    private static void validateEndpoint(String name, String endpoint) {
        Assert.isTrue(
                endpoint != null && endpoint.startsWith("/") && !endpoint.startsWith("//") && !endpoint.contains("?")
                        && !endpoint.contains("#") && !endpoint.contains("\\"),
                "Invalid MCP endpoint path for connection " + name);
    }

}
