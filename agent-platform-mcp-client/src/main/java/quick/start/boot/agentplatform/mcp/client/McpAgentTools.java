package quick.start.boot.agentplatform.mcp.client;

import io.modelcontextprotocol.client.McpSyncClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.mcp.SyncMcpToolCallback;
import org.springframework.ai.mcp.ToolContextToMcpMetaConverter;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.util.Assert;
import quick.start.boot.agentplatform.springai.*;

/** 每次执行独立连接；复用官方发现并治理调用错误，不维护跨用户 Client 缓存。 */
public final class McpAgentTools {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(McpAgentTools.class);

    private static final String CONTEXT_KEY = McpAgentTools.class.getName();

    private final McpClientProperties properties;

    private final McpClientFactory clients;

    public McpAgentTools(McpClientProperties properties, McpTokenResolver tokens) {
        this(properties, new DefaultMcpClientFactory(properties, tokens));
    }

    public McpAgentTools(McpClientProperties properties, McpClientFactory clients) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clients = Objects.requireNonNull(clients, "clients");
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
            var connection = properties.connections().get(name);
            var client = McpPreparationLogging.run(name, McpConnectionException.Stage.CREATE, context, () -> {
                var created = Objects.requireNonNull(clients.create(name, input.metadata(), context),
                        "MCP client factory returned null");
                context.register(created);
                context.ensureActive();
                Assert.isTrue(!created.isInitialized(), "MCP client factory must return an uninitialized client");
                return created;
            });
            McpPreparationLogging.run(name, McpConnectionException.Stage.INITIALIZE, context, client::initialize);
            context.ensureActive();
            var tools = McpPreparationLogging.run(name, McpConnectionException.Stage.DISCOVER, context,
                    () -> discover(name, connection, client, context));
            log.info("agent.mcp.tools.discovered executionId={} connection={} toolCount={}", context.executionId(),
                    name, tools.size());
            return tools;
        }
        catch (McpConnectionException error) {
            log.warn(
                    "agent.mcp.connection.failed executionId={} connection={} stage={} category={} httpStatus={} errorType={} rootCauseType={}",
                    context.executionId(), error.connection(), error.stage(), error.category(), error.httpStatus(),
                    error.errorType(), error.rootCauseType());
            throw error;
        }
    }

    /** 显式绑定到 AgentClientFactory.Builder.toolResolver，不替换平台默认 resolver。 */
    public List<ToolCallback> resolve(AgentToolRequest request) {
        if (request.context().get(CONTEXT_KEY) instanceof PreparedTools prepared && prepared.owner == this) {
            prepared.context.ensureActive();
            return prepared.tools;
        }
        throw new IllegalStateException("MCP preparation is required for this execution");
    }

    private List<ToolCallback> discover(String name, McpClientProperties.Connection connection, McpSyncClient client,
            AgentPreparationContext execution) {
        ToolContextToMcpMetaConverter converter = context -> {
            var meta = new LinkedHashMap<String, Object>();
            connection.metadataKeys().forEach(key -> {
                Object value = context.getContext().get(key);
                if (value instanceof String text && text.length() <= 512) {
                    meta.put(key, text);
                }
            });
            return Map.copyOf(meta);
        };
        var provider = SyncMcpToolCallbackProvider.builder()
            .mcpClients(client)
            .toolFilter((info, tool) -> connection.tools().contains(tool.name()))
            .toolNamePrefixGenerator((info, tool) -> name + "__" + tool.name())
            .toolContextToMcpMetaConverter(converter)
            .build();
        return java.util.Arrays.stream(provider.getToolCallbacks())
            .<ToolCallback>map(callback -> new ManagedMcpToolCallback(name, client, (SyncMcpToolCallback) callback,
                    converter, execution))
            .toList();
    }

    private record PreparedTools(McpAgentTools owner, AgentPreparationContext context, List<ToolCallback> tools) {
        @Override
        public String toString() {
            return "PreparedMcpTools[REDACTED]";
        }
    }

}
