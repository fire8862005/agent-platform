package quick.start.boot.agentplatform.mcp.client;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.util.Assert;
import quick.start.boot.agentplatform.springai.*;

/** 每次执行独立连接；复用官方发现与回调，不维护跨用户 Client 缓存。 */
public final class McpAgentTools {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(McpAgentTools.class);

    private static final String CONTEXT_KEY = McpAgentTools.class.getName();

    private final McpClientProperties properties;

    private final McpTokenResolver tokens;

    public McpAgentTools(McpClientProperties properties, McpTokenResolver tokens) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.tokens = Objects.requireNonNull(tokens, "tokens");
    }

    /** 连接名由可信应用选择；凭据在每次执行/订阅的准备阶段重新获取。 */
    public AgentRequestPreparer prepare(String... connectionNames) {
        var names = List.of(connectionNames);
        Assert.isTrue(!names.isEmpty() && names.stream().distinct().count() == names.size(),
                "MCP connections must be nonempty and unique");
        names.forEach(name -> Assert.isTrue(properties.connections().containsKey(name), "Unknown MCP connection"));
        return (input, context) -> {
            Assert.hasText(input.metadata().subjectId(), "Authenticated MCP caller subject is required");
            var tools = new ArrayList<ToolCallback>();
            for (String name : names) {
                context.ensureActive();
                tools.addAll(prepareConnection(name, input, context));
            }
            return AgentPreparationResult.builder()
                .toolContext(Map.of(CONTEXT_KEY, new PreparedTools(this, context, List.copyOf(tools))))
                .build();
        };
    }

    private List<ToolCallback> prepareConnection(String name, AgentPreparationInput input,
            AgentPreparationContext context) {
        try {
            var token = token(name, input);
            var connection = properties.connections().get(name);
            var client = initialize(name, connection, token, context);
            context.ensureActive();
            return discover(name, connection, client);
        }
        catch (McpConnectionException error) {
            log.warn(
                    "agent.mcp.connection.failed executionId={} connection={} stage={} category={} httpStatus={} errorType={} rootCauseType={}",
                    context.executionId(), error.connection(), error.stage(), error.category(), error.httpStatus(),
                    error.errorType(), error.rootCauseType());
            throw error;
        }
    }

    /** 显式绑定到 AgentDefinition，不替换平台默认 resolver。 */
    public List<ToolCallback> resolve(AgentToolRequest request) {
        if (request.context().get(CONTEXT_KEY) instanceof PreparedTools prepared && prepared.owner == this) {
            prepared.context.ensureActive();
            return prepared.tools;
        }
        throw new IllegalStateException("MCP preparation is required for this execution");
    }

    private McpAccessToken token(String name, AgentPreparationInput input) {
        try {
            var token = Objects.requireNonNull(tokens.resolve(name, input.metadata()),
                    "MCP token resolver returned null");
            token.ensureValid();
            return token;
        }
        catch (RuntimeException error) {
            throw new McpConnectionException(name, McpConnectionException.Stage.CREDENTIAL, error);
        }
    }

    private McpSyncClient client(McpClientProperties.Connection connection, McpAccessToken token,
            AgentPreparationContext context) {
        Duration remaining = context.remaining();
        Duration timeout = connection.requestTimeout().compareTo(remaining) <= 0 ? connection.requestTimeout()
                : remaining;
        var transport = HttpClientStreamableHttpTransport.builder(connection.baseUrl().toString())
            .endpoint(connection.endpoint())
            .openConnectionOnStartup(false)
            .clientBuilder(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER))
            .connectTimeout(connection.connectTimeout())
            .customizeRequest(request -> {
                token.authorize(request);
                request.timeout(timeout);
            })
            .build();
        return McpClient.sync(transport).requestTimeout(timeout).build();
    }

    private McpSyncClient initialize(String name, McpClientProperties.Connection connection, McpAccessToken token,
            AgentPreparationContext context) {
        try {
            var client = client(connection, token, context);
            context.register(client);
            context.ensureActive();
            client.initialize();
            return client;
        }
        catch (RuntimeException error) {
            throw new McpConnectionException(name, McpConnectionException.Stage.INITIALIZE, error);
        }
    }

    private List<ToolCallback> discover(String name, McpClientProperties.Connection connection, McpSyncClient client) {
        try {
            var provider = SyncMcpToolCallbackProvider.builder()
                .mcpClients(client)
                .toolFilter((info, tool) -> connection.tools().contains(tool.name()))
                .toolNamePrefixGenerator((info, tool) -> name + "__" + tool.name())
                .toolContextToMcpMetaConverter(context -> {
                    var meta = new LinkedHashMap<String, Object>();
                    connection.metadataKeys().forEach(key -> {
                        Object value = context.getContext().get(key);
                        if (value instanceof String text && text.length() <= 512) {
                            meta.put(key, text);
                        }
                    });
                    return Map.copyOf(meta);
                })
                .build();
            return List.of(provider.getToolCallbacks());
        }
        catch (RuntimeException error) {
            throw new McpConnectionException(name, McpConnectionException.Stage.DISCOVER, error);
        }
    }

    private record PreparedTools(McpAgentTools owner, AgentPreparationContext context, List<ToolCallback> tools) {
        @Override
        public String toString() {
            return "PreparedMcpTools[REDACTED]";
        }
    }

}
