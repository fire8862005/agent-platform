package quick.start.boot.agentplatform.mcp.client;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.mcp.SyncMcpToolCallback;
import org.springframework.ai.mcp.ToolContextToMcpMetaConverter;
import org.springframework.ai.util.JsonHelper;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.util.StringUtils;
import quick.start.boot.agentplatform.springai.AgentPreparationContext;

/** 官方发现负责定义；托管调用在原始错误进入官方回调日志之前收敛。 */
final class ManagedMcpToolCallback implements ToolCallback {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ManagedMcpToolCallback.class);

    private static final JsonHelper JSON = new JsonHelper();

    private final String connection;

    private final McpSyncClient client;

    private final SyncMcpToolCallback discovered;

    private final ToolContextToMcpMetaConverter converter;

    private final AgentPreparationContext execution;

    ManagedMcpToolCallback(String connection, McpSyncClient client, SyncMcpToolCallback discovered,
            ToolContextToMcpMetaConverter converter, AgentPreparationContext execution) {
        this.connection = connection;
        this.client = client;
        this.discovered = discovered;
        this.converter = converter;
        this.execution = execution;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return discovered.getToolDefinition();
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return discovered.getToolMetadata();
    }

    @Override
    public String call(String input) {
        return call(input, null);
    }

    @Override
    public String call(String input, ToolContext context) {
        execution.ensureActive();
        McpSchema.CallToolResult result;
        try {
            var request = McpSchema.CallToolRequest.builder(discovered.getOriginalToolName())
                .arguments(JSON.fromJsonToMap(StringUtils.hasText(input) ? input : "{}"))
                .meta(context == null ? null : converter.convert(context))
                .build();
            result = java.util.Objects.requireNonNull(client.callTool(request), "Missing MCP tool result");
        }
        catch (RuntimeException error) {
            throw failed("CLIENT_ERROR", McpFailureDetails.snapshot(McpConnectionException.Category.UNKNOWN, error));
        }
        if (Boolean.TRUE.equals(result.isError())) {
            throw failed("REMOTE_ERROR", null);
        }
        return serialize(result);
    }

    private String serialize(McpSchema.CallToolResult result) {
        try {
            return JSON.toJson(result.content());
        }
        catch (RuntimeException error) {
            throw failed("RESULT_ERROR", McpFailureDetails.snapshot(McpConnectionException.Category.UNKNOWN, error));
        }
    }

    private ToolExecutionException failed(String reason, McpFailureDetails details) {
        log.warn(
                "agent.mcp.tool.failed executionId={} connection={} tool={} reason={} category={} httpStatus={} errorType={} rootCauseType={}",
                execution.executionId(), connection, discovered.getOriginalToolName(), reason,
                details == null ? null : details.category(), details == null ? null : details.httpStatus(),
                details == null ? null : details.errorType(), details == null ? null : details.rootCauseType());
        return new ToolExecutionException(getToolDefinition(),
                new IllegalStateException("MCP tool failed: executionId=" + execution.executionId() + ", connection="
                        + connection + ", tool=" + discovered.getOriginalToolName() + ", reason=" + reason));
    }

}
