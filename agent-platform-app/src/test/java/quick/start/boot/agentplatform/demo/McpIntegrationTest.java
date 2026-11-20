package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.core.*;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.*;
import com.sun.net.httpserver.*;
import io.micrometer.observation.ObservationRegistry;
import io.modelcontextprotocol.client.*;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class McpIntegrationTest {

    @Test
    void exampleProfileIsOptInAndUsesItsMetadataWhitelist() throws Exception {
        var runner = new org.springframework.boot.test.context.runner.ApplicationContextRunner()
            .withConfiguration(org.springframework.boot.autoconfigure.AutoConfigurations
                .of(quick.start.boot.agentplatform.mcp.client.McpClientAutoConfiguration.class))
            .withUserConfiguration(quick.start.boot.agentplatform.demo.config.DemoMcpConfiguration.class);
        runner.run(context -> assertThat(context).doesNotHaveBean(McpSyncClient.class));
        try (var server = new ProtocolServer()) {
            var model = TestChatModels.create();
            when(model.call(any(Prompt.class))).thenAnswer(call -> {
                var options = (ToolCallingChatOptions) ((Prompt) call.getArgument(0)).getOptions();
                return response(
                        options.getToolCallbacks().getFirst().call("{}", new ToolContext(options.getToolContext())));
            });
            runner
                .withPropertyValues("spring.profiles.active=mcp-example", "agent.platform.mcp.client.enabled=true",
                        "agent.platform.mcp.client.connections.business.base-url=http://127.0.0.1:"
                                + server.server.getAddress().getPort(),
                        "agent.platform.mcp.client.connections.business.tools=lookup",
                        "agent.platform.mcp.client.connections.business.metadata-keys=requestRef",
                        "sample.mcp.token=adapter-only-token", "sample.mcp.subject-id=operator",
                        "sample.mcp.tenant-id=local",
                        "sample.mcp.expires-at=" + java.time.Instant.now().plusSeconds(60))
                .withBean(ChatClient.Builder.class, () -> ChatClient.builder(model))
                .withBean(AgentClientFactory.class, () -> {
                    var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(3), Duration.ofSeconds(3),
                            Duration.ofSeconds(3));
                    return new AgentClientFactory(new AgentRequestExecutor(input -> List.of(), new ObjectMapper(),
                            properties, ObservationRegistry.NOOP), properties);
                })
                .run(context -> {
                    assertThat(context).hasNotFailed()
                        .doesNotHaveBean(McpSyncClient.class)
                        .doesNotHaveBean(AgentClient.class);
                    assertThat(server.requests).isEmpty();
                    var agent = context
                        .getBean(quick.start.boot.agentplatform.demo.config.DemoMcpConfiguration.McpExampleAgent.class)
                        .client();
                    var mcp = context.getBean(quick.start.boot.agentplatform.mcp.client.McpAgentTools.class);
                    agent.answer(AgentRequest.builder("lookup")
                        .subjectId("operator")
                        .tenantId("local")
                        .prepare(mcp.prepare("business"))
                        .toolContext(Map.of("requestRef", "public-ref", "secret", "private-value"))
                        .build());
                    agent.answer(AgentRequest.builder("lookup")
                        .subjectId("operator")
                        .tenantId("local")
                        .prepare(mcp.prepare("business"))
                        .toolContext(Map.of("requestRef", 42))
                        .build());
                    var calls = server.requests.stream()
                        .filter(n -> n.path("method").asString().equals("tools/call"))
                        .toList();
                    assertThat(calls).hasSize(2);
                    assertThat(calls.getFirst().path("params").path("_meta").toString())
                        .isEqualTo("{\"requestRef\":\"public-ref\"}");
                    assertThat(calls.getLast().path("params").path("_meta").isEmpty()).isTrue();
                    assertThat(calls).allSatisfy(body -> assertThat(body.toString()).doesNotContain("private-value",
                            "adapter-only-token", AgentRequestContext.ADVISOR_CONTEXT_KEY));
                    assertThat(server.authorizations).isNotEmpty().allMatch("Bearer adapter-only-token"::equals);
                    var controller = new DemoMcpController(context.getBean(
                            quick.start.boot.agentplatform.demo.config.DemoMcpConfiguration.McpExampleAgent.class), mcp,
                            context.getEnvironment(), mock(quick.start.boot.agentplatform.web.AgentSseSupport.class));
                    assertThat(controller.answer(new AgentQuestion("lookup", null)).answer()).contains("customer");
                    assertThatThrownBy(() -> agent.answer(AgentRequest.builder("lookup")
                        .subjectId("another-user")
                        .tenantId("local")
                        .prepare(mcp.prepare("business"))
                        .build())).hasStackTraceContaining("stage=CREDENTIAL");
                });
        }
    }

    @Test
    void officialClientDiscoversSelectsAndCallsToolsWithExplicitMetadataAndEvidence() throws Exception {
        try (var server = new ProtocolServer(); var client = server.client()) {
            client.initialize();
            var tools = SyncMcpToolCallbackProvider.builder()
                .mcpClients(client)
                .toolContextToMcpMetaConverter(context -> Map.of("requestRef", context.getContext().get("requestRef")))
                .build();
            var all = List.of(tools.getToolCallbacks());
            assertThat(all).hasSize(2);
            var selected = all.stream()
                .filter(t -> t.getToolDefinition().name().endsWith("lookup"))
                .findFirst()
                .orElseThrow();
            var calls = new AtomicInteger();
            var model = TestChatModels.create();
            when(model.call(any(Prompt.class))).thenAnswer(call -> {
                var options = (ToolCallingChatOptions) ((Prompt) call.getArgument(0)).getOptions();
                assertThat(options.getToolCallbacks()).hasSize(1);
                assertThat(options.getToolCallbacks().getFirst().getToolDefinition().inputSchema())
                    .contains("customerId");
                String result = options.getToolCallbacks()
                    .getFirst()
                    .call("{\"customerId\":\"C1001\"}", new ToolContext(options.getToolContext()));
                calls.incrementAndGet();
                return response(result);
            });
            var agent = agent(model,
                    input -> Boolean.TRUE.equals(input.context().get("allowed")) ? List.of(selected) : List.of(),
                    Duration.ofSeconds(3));
            var request = AgentRequest.builder("lookup")
                .toolContext(Map.of("allowed", true, "requestRef", "request-1", "secret", "never-forward"))
                .build();
            for (int i = 0; i < 2; i++) {
                var answer = agent.answer(request);
                assertThat(answer.evidence()).singleElement().isInstanceOfSatisfying(ToolEvidence.class, evidence -> {
                    assertThat(evidence.status()).isEqualTo(EvidenceRecord.Status.SUCCEEDED);
                    assertThat(evidence.arguments()).containsEntry("customerId", "C1001");
                });
                assertThat(answer.answer()).contains("customer");
            }
            assertThat(calls).hasValue(2);
            assertThat(server.requests.stream().filter(n -> n.path("method").asString().equals("tools/call")))
                .hasSize(2)
                .allSatisfy(body -> {
                    assertThat(body.path("params").path("name").asString()).isEqualTo("lookup");
                    assertThat(body.path("params").path("_meta").path("requestRef").asString()).isEqualTo("request-1");
                    assertThat(body.toString()).doesNotContain("never-forward",
                            AgentRequestContext.ADVISOR_CONTEXT_KEY);
                });
            var deniedModel = TestChatModels.create();
            when(deniedModel.call(any(Prompt.class))).thenAnswer(call -> {
                assertThat(((ToolCallingChatOptions) ((Prompt) call.getArgument(0)).getOptions()).getToolCallbacks())
                    .isEmpty();
                return response("no tools");
            });
            agent(deniedModel, input -> List.of(), Duration.ofSeconds(3)).answer(AgentRequest.of("denied"));
            assertThat(server.toolCalls).hasValue(2);
        }
    }

    @Test
    void remoteProtocolErrorFailsExecutionAndRetainsFailedEvidence() throws Exception {
        try (var server = new ProtocolServer(); var client = server.client()) {
            client.initialize();
            server.fail = true;
            var tools = SyncMcpToolCallbackProvider.builder()
                .mcpClients(client)
                .toolContextToMcpMetaConverter(org.springframework.ai.mcp.ToolContextToMcpMetaConverter.noOp())
                .build();
            var tool = tools.getToolCallbacks()[0];
            var model = TestChatModels.create();
            when(model.call(any(Prompt.class))).thenAnswer(call -> {
                var options = (ToolCallingChatOptions) ((Prompt) call.getArgument(0)).getOptions();
                return response(
                        options.getToolCallbacks().getFirst().call("{}", new ToolContext(options.getToolContext())));
            });
            assertThatThrownBy(
                    () -> agent(model, input -> List.of(tool), Duration.ofSeconds(3)).answer(AgentRequest.of("fail")))
                .isInstanceOfSatisfying(AgentExecutionException.class,
                        error -> assertThat(error.evidence()).singleElement()
                            .satisfies(
                                    evidence -> assertThat(evidence.status()).isEqualTo(EvidenceRecord.Status.FAILED)));
            assertThat(server.toolCalls).hasValue(1);
        }
    }

    @Test
    void cancellingPlatformExecutionStopsWaitingForSlowMcpCall() throws Exception {
        try (var server = new ProtocolServer(); var client = server.client()) {
            client.initialize();
            server.slow = true;
            var tool = SyncMcpToolCallbackProvider.builder()
                .mcpClients(client)
                .toolContextToMcpMetaConverter(org.springframework.ai.mcp.ToolContextToMcpMetaConverter.noOp())
                .build()
                .getToolCallbacks()[0];
            var stopped = new CountDownLatch(1);
            var model = TestChatModels.create();
            when(model.stream(any(Prompt.class))).thenAnswer(call -> {
                var options = (ToolCallingChatOptions) ((Prompt) call.getArgument(0)).getOptions();
                try {
                    toolCall(options);
                }
                finally {
                    stopped.countDown();
                }
                return reactor.core.publisher.Flux.just(response("late"));
            });
            var subscription = agent(model, input -> List.of(tool), Duration.ofSeconds(3))
                .answerStream(AgentRequest.of("slow"))
                .subscribe();
            try {
                assertThat(server.entered.await(2, TimeUnit.SECONDS)).isTrue();
                subscription.dispose();
                assertThat(stopped.await(2, TimeUnit.SECONDS)).isTrue();
            }
            finally {
                server.release.countDown();
                subscription.dispose();
            }
        }
    }

    private void toolCall(ToolCallingChatOptions options) {
        options.getToolCallbacks().getFirst().call("{}", new ToolContext(options.getToolContext()));
    }

    private AgentClient agent(ChatModel model, AgentToolResolver resolver, Duration timeout) {
        var properties = new AgentProperties(2000, 32000, "", timeout, timeout, timeout);
        var executor = new AgentRequestExecutor(resolver, new ObjectMapper(), properties, ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, properties)
            .create(AgentDefinition.builder("mcp", ChatClient.builder(model).build()).toolResolver(resolver).build());
    }

    private ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private static final class ProtocolServer implements AutoCloseable {

        private final ObjectMapper json = new ObjectMapper();

        private final HttpServer server;

        private final ExecutorService workers = Executors.newCachedThreadPool();

        private final List<JsonNode> requests = new CopyOnWriteArrayList<>();

        private final List<String> authorizations = new CopyOnWriteArrayList<>();

        private final AtomicInteger toolCalls = new AtomicInteger();

        private final CountDownLatch entered = new CountDownLatch(1);

        private final CountDownLatch release = new CountDownLatch(1);

        private volatile boolean fail;

        private volatile boolean slow;

        ProtocolServer() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(workers);
            server.createContext("/mcp", this::handle);
            server.start();
        }

        McpSyncClient client() {
            return McpClient
                .sync(HttpClientStreamableHttpTransport.builder("http://127.0.0.1:" + server.getAddress().getPort())
                    .endpoint("/mcp")
                    .openConnectionOnStartup(false)
                    .build())
                .requestTimeout(Duration.ofSeconds(3))
                .build();
        }

        private void handle(HttpExchange exchange) throws java.io.IOException {
            if (!exchange.getRequestMethod().equals("POST")) {
                exchange.sendResponseHeaders(405, -1);
                exchange.close();
                return;
            }
            var body = json.readTree(exchange.getRequestBody());
            authorizations.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            requests.add(body);
            if (!body.has("id")) {
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
                return;
            }
            var response = json.createObjectNode().put("jsonrpc", "2.0").set("id", body.get("id"));
            String method = body.path("method").asString();
            JsonNode result = switch (method) {
                case "initialize" -> json.readTree(
                        "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{\"tools\":{\"listChanged\":true}},\"serverInfo\":{\"name\":\"test\",\"version\":\"1\"}}");
                case "tools/list" -> json.readTree(
                        "{\"tools\":[{\"name\":\"lookup\",\"description\":\"lookup customer\",\"inputSchema\":{\"type\":\"object\",\"properties\":{\"customerId\":{\"type\":\"string\"}}}},{\"name\":\"hidden\",\"description\":\"hidden\",\"inputSchema\":{\"type\":\"object\"}}]}");
                case "tools/call" -> call();
                default -> json.createObjectNode();
            };
            if (method.equals("tools/call") && fail)
                ((tools.jackson.databind.node.ObjectNode) response).set("error",
                        json.readTree("{\"code\":-32603,\"message\":\"remote failure\"}"));
            else
                ((tools.jackson.databind.node.ObjectNode) response).set("result", result);
            byte[] bytes = json.writeValueAsBytes(response);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        }

        private JsonNode call() throws java.io.IOException {
            toolCalls.incrementAndGet();
            entered.countDown();
            if (slow) {
                try {
                    release.await(5, TimeUnit.SECONDS);
                }
                catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                }
            }
            return json.readTree("{\"content\":[{\"type\":\"text\",\"text\":\"customer C1001\"}],\"isError\":false}");
        }

        public void close() {
            release.countDown();
            server.stop(0);
            workers.shutdownNow();
        }

    }

}
