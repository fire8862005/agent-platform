package quick.start.boot.agentplatform.sample.ruoyi;

import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentToolResolver;
import quick.start.boot.agentplatform.mcp.client.McpAccessToken;
import quick.start.boot.agentplatform.mcp.client.McpAgentTools;
import quick.start.boot.agentplatform.mcp.client.McpClientProperties;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.observation.ObservationRegistry;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.mcp.ToolContextToMcpMetaConverter;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.execution.DefaultToolExecutionExceptionProcessor;

/** 仅替换模型 HTTP 响应；工具循环、MCP 传输和平台执行均使用真实实现。 */
final class McpAgentProbe implements AutoCloseable {

    private final ObjectMapper json = new ObjectMapper();

    private final HttpServer modelServer;

    final List<JsonNode> requests = new CopyOnWriteArrayList<>();

    McpAgentProbe(String toolName, String arguments) throws IOException {
        modelServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        modelServer.createContext("/v1/chat/completions", exchange -> {
            JsonNode request = json.readTree(exchange.getRequestBody());
            requests.add(request);
            JsonNode last = request.path("messages").get(request.path("messages").size() - 1);
            boolean finished = "tool".equals(last.path("role").asString());
            Map<String, Object> message = finished
                    ? Map.of("role", "assistant", "content", "RuoYi result: " + last.path("content").asString())
                    : Map.of("role", "assistant", "content", "", "tool_calls", List.of(Map.of("id", "probe-call",
                            "type", "function", "function", Map.of("name", toolName, "arguments", arguments))));
            byte[] bytes = json.writeValueAsBytes(Map
                .of("id", "probe", "object", "chat.completion", "created", 0, "model", "probe", "choices", List
                    .of(Map.of("index", 0, "message", message, "finish_reason", finished ? "stop" : "tool_calls"))));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        modelServer.start();
    }

    static McpSyncClient connect(int port) {
        return connect(port, DelegationTestSupport.TOKEN);
    }

    static McpSyncClient connect(int port, String token) {
        var transport = HttpClientStreamableHttpTransport.builder("http://127.0.0.1:" + port)
            .endpoint("/mcp")
            .addHttpRequestCustomizer((request, method, uri, body, transportContext) -> request.header("Authorization",
                    "Bearer " + token))
            .connectTimeout(Duration.ofSeconds(3))
            .build();
        var client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(10)).build();
        try {
            client.initialize();
            return client;
        }
        catch (RuntimeException error) {
            client.close();
            throw error;
        }
    }

    AgentClient agent(McpSyncClient client, String toolName) {
        var provider = SyncMcpToolCallbackProvider.builder()
            .mcpClients(client)
            .toolContextToMcpMetaConverter(ToolContextToMcpMetaConverter.noOp())
            .build();
        var selected = List.of(provider.getToolCallbacks())
            .stream()
            .filter(tool -> tool.getToolDefinition().name().equals(toolName))
            .findFirst()
            .orElseThrow();
        return agent(ignored -> List.of(selected));
    }

    AgentClient.Answer managedAnswer(int port, String token, String toolName, String subject) {
        var connection = new McpClientProperties.Connection(java.net.URI.create("http://127.0.0.1:" + port), "/mcp",
                Duration.ofSeconds(3), Duration.ofSeconds(10), java.util.Set.of(toolName), java.util.Set.of());
        var tools = new McpAgentTools(new McpClientProperties(Map.of("business", connection)),
                (name, caller) -> new McpAccessToken(token, java.time.Instant.now().plusSeconds(60)));
        return agent(tools::resolve)
            .answer(AgentRequest.builder("查询部门").subjectId(subject).prepare(tools.prepare("business")).build());
    }

    private AgentClient agent(AgentToolResolver resolver) {
        var manager = DefaultToolCallingManager.builder()
            .toolExecutionExceptionProcessor(new DefaultToolExecutionExceptionProcessor(true))
            .build();
        var model = OpenAiChatModel.builder()
            .options(OpenAiChatOptions.builder()
                .baseUrl("http://127.0.0.1:" + modelServer.getAddress().getPort() + "/v1")
                .apiKey("local-probe-key")
                .model("probe")
                .build())
            .build();
        var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(15), Duration.ofSeconds(15),
                Duration.ofSeconds(15));
        var executor = new AgentRequestExecutor(ignored -> List.of(), json, properties, ObservationRegistry.NOOP);
        return new AgentClientFactory(executor,
                properties)
            .create(AgentDefinition.builder("ruoyi",
                    ChatClient.builder(model)
                        .defaultAdvisors(ToolCallingAdvisor.builder().toolCallingManager(manager).build())
                        .build())
                .toolResolver(resolver)
                .build());
    }

    @Override
    public void close() {
        modelServer.stop(0);
    }

}
