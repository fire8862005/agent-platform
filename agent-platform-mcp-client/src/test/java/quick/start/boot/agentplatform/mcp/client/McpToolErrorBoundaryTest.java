package quick.start.boot.agentplatform.mcp.client;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import static org.assertj.core.api.Assertions.*;

@ExtendWith(OutputCaptureExtension.class)
class McpToolErrorBoundaryTest {

    @Test
    void remoteToolErrorNeverLogsOrPropagatesItsBodyAndKeepsEvidenceAndCleanup(CapturedOutput output) throws Exception {
        try (var server = new McpAgentToolsTest.ProtocolServer()) {
            server.fail = true;
            var tools = McpAgentToolsTest.tools(server);
            var failure = (AgentExecutionException) catchException(
                    () -> McpAgentToolsTest.agent(tools).answer(McpAgentToolsTest.request(tools, "alice", "tenant-a")));
            assertThat(stack(failure)).doesNotContain("test-token", "TextContent", "annotations");
            assertThat(output.getAll()).doesNotContain("test-token", "TextContent");
            assertThat(output.getAll().lines().filter(line -> line.contains("agent.mcp.tool.failed"))).singleElement()
                .satisfies(line -> assertThat(line).contains("executionId=" + failure.executionId(),
                        "connection=business", "tool=lookup", "reason=REMOTE_ERROR"));
            assertThat(failure.evidence()).singleElement()
                .satisfies(evidence -> assertThat(evidence.status()).isEqualTo(EvidenceRecord.Status.FAILED));
            server.awaitClosed(1);
        }
    }

    @Test
    void clientFailureKeepsSafeTypesAndToolDefinitionWithoutChangingGlobalLogging(CapturedOutput output)
            throws Exception {
        var client = org.mockito.Mockito.mock(io.modelcontextprotocol.client.McpSyncClient.class);
        org.mockito.Mockito.when(client.getClientInfo())
            .thenReturn(io.modelcontextprotocol.spec.McpSchema.Implementation.builder("test", "1").build());
        org.mockito.Mockito.when(client.getClientCapabilities())
            .thenReturn(io.modelcontextprotocol.spec.McpSchema.ClientCapabilities.builder().build());
        var mapper = new tools.jackson.databind.ObjectMapper();
        var remote = mapper.readValue(
                "{\"name\":\"lookup\",\"description\":\"lookup description\",\"inputSchema\":{\"type\":\"object\",\"properties\":{\"id\":{\"type\":\"integer\"}}}}",
                io.modelcontextprotocol.spec.McpSchema.Tool.class);
        org.mockito.Mockito.when(client.listTools())
            .thenReturn(io.modelcontextprotocol.spec.McpSchema.ListToolsResult.builder(List.of(remote)).build());
        org.mockito.Mockito.when(client.callTool(org.mockito.ArgumentMatchers.any()))
            .thenThrow(new RuntimeException("private-call-response",
                    new java.net.SocketTimeoutException("private-endpoint")));
        try (var server = new McpAgentToolsTest.ProtocolServer()) {
            var properties = new McpClientProperties(Map.of("business", server.connection()));
            var tools = new McpAgentTools(properties, (name, caller, context) -> client);
            var model = TestChatModels.create();
            org.mockito.Mockito
                .when(model.call(org.mockito.ArgumentMatchers.any(org.springframework.ai.chat.prompt.Prompt.class)))
                .thenAnswer(invocation -> {
                    var prompt = (org.springframework.ai.chat.prompt.Prompt) invocation.getArgument(0);
                    var options = (org.springframework.ai.model.tool.ToolCallingChatOptions) prompt.getOptions();
                    var callback = options.getToolCallbacks().getFirst();
                    assertThat(callback.getToolDefinition().name()).isEqualTo("business__lookup");
                    assertThat(callback.getToolDefinition().description()).isEqualTo("lookup description");
                    assertThat(callback.getToolDefinition().inputSchema()).contains("integer");
                    callback.call("{\"id\":1}",
                            new org.springframework.ai.chat.model.ToolContext(options.getToolContext()));
                    throw new AssertionError("Expected tool failure");
                });
            var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory
                .getLogger("org.springframework.ai.mcp.SyncMcpToolCallback");
            var level = logger.getLevel();
            var failure = (AgentExecutionException) catchException(() -> McpAgentToolsTest.agent(tools, model)
                .answer(McpAgentToolsTest.request(tools, "alice", "tenant-a")));
            assertThat(stack(failure)).doesNotContain("private-");
            assertThat(output.getAll()).contains("category=TIMEOUT", "rootCauseType=java.net.SocketTimeoutException")
                .doesNotContain("private-");
            assertThat(logger.getLevel()).isEqualTo(level);
            org.mockito.Mockito.verify(client).close();
        }
    }

    @Test
    void successfulContentArgumentsAndNullErrorFlagKeepNativeSemantics() throws Exception {
        var client = org.mockito.Mockito.mock(io.modelcontextprotocol.client.McpSyncClient.class);
        var mapper = new tools.jackson.databind.ObjectMapper();
        var callback = callback(client);
        assertThat(callback.getToolMetadata()).isNotNull();
        for (String flag : List.of("null", "false")) {
            var result = mapper.readValue(
                    "{\"isError\":" + flag + ",\"content\":[{\"type\":\"text\",\"text\":\"business data\"}]}",
                    io.modelcontextprotocol.spec.McpSchema.CallToolResult.class);
            org.mockito.Mockito.when(client.callTool(org.mockito.ArgumentMatchers.any())).thenReturn(result);
            for (String input : java.util.Arrays.asList(null, "", "  ", "{\"id\":1}")) {
                var context = new org.springframework.ai.chat.model.ToolContext(Map.of("requestRef", "ref"));
                assertThat(mapper.readTree(callback.call(input, context)))
                    .isEqualTo(mapper.valueToTree(result.content()));
                var captured = org.mockito.ArgumentCaptor
                    .forClass(io.modelcontextprotocol.spec.McpSchema.CallToolRequest.class);
                org.mockito.Mockito.verify(client, org.mockito.Mockito.atLeastOnce()).callTool(captured.capture());
                assertThat(captured.getValue().name()).isEqualTo("lookup");
                assertThat(captured.getValue().meta()).containsExactlyEntriesOf(Map.of("requestRef", "ref"));
                assertThat(captured.getValue().arguments())
                    .isEqualTo(input != null && input.contains("id") ? Map.of("id", 1) : Map.of());
            }
        }
        assertThat(callback.call("{}")).contains("business data");
    }

    @Test
    void invalidArgumentsAndResultsCannotExposeRawData(CapturedOutput output) throws Exception {
        var client = org.mockito.Mockito.mock(io.modelcontextprotocol.client.McpSyncClient.class);
        var callback = callback(client);
        assertThat(stack(catchThrowable(() -> callback.call("private-input")))).doesNotContain("private-");
        org.mockito.Mockito.verify(client, org.mockito.Mockito.never()).callTool(org.mockito.ArgumentMatchers.any());
        assertThat(stack(catchThrowable(() -> callback.call("{}")))).doesNotContain("NullPointerException");
        var result = org.mockito.Mockito.mock(io.modelcontextprotocol.spec.McpSchema.CallToolResult.class);
        org.mockito.Mockito.when(result.content()).thenThrow(new IllegalStateException("private-result"));
        org.mockito.Mockito.when(client.callTool(org.mockito.ArgumentMatchers.any())).thenReturn(result);
        assertThat(stack(catchThrowable(() -> callback.call("{}")))).doesNotContain("private-");
        assertThat(output.getAll()).contains("reason=CLIENT_ERROR", "reason=RESULT_ERROR").doesNotContain("private-");
    }

    private static ManagedMcpToolCallback callback(io.modelcontextprotocol.client.McpSyncClient client)
            throws Exception {
        org.mockito.Mockito.when(client.getClientInfo())
            .thenReturn(io.modelcontextprotocol.spec.McpSchema.Implementation.builder("test", "1").build());
        var tool = new tools.jackson.databind.ObjectMapper().readValue(
                "{\"name\":\"lookup\",\"description\":\"lookup\",\"inputSchema\":{\"type\":\"object\",\"properties\":{}}}",
                io.modelcontextprotocol.spec.McpSchema.Tool.class);
        var context = org.mockito.Mockito.mock(quick.start.boot.agentplatform.springai.AgentPreparationContext.class);
        org.mockito.Mockito.when(context.executionId()).thenReturn("execution-ref");
        return new ManagedMcpToolCallback("business", client,
                org.springframework.ai.mcp.SyncMcpToolCallback.builder().mcpClient(client).tool(tool).build(),
                supplied -> Map.of("requestRef", supplied.getContext().get("requestRef")), context);
    }

    private static String stack(Throwable error) {
        var writer = new java.io.StringWriter();
        error.printStackTrace(new java.io.PrintWriter(writer));
        return writer.toString();
    }

}
