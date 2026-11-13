package quick.start.boot.agentplatform.mcp.client;

import tools.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.observation.ObservationRegistry;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class McpAgentToolsTest {

    @Test
    void executionUsesFreshUserTokenAndOnlyExplicitToolsAndMetadata() throws Exception {
        try (var server = new ProtocolServer()) {
            var resolutions = new AtomicInteger();
            var tools = new McpAgentTools(new McpClientProperties(Map.of("business", server.connection())),
                    (name, caller) -> {
                        assertThat(name).isEqualTo("business");
                        return new McpAccessToken(caller.subjectId() + "-" + resolutions.incrementAndGet(),
                                Instant.now().plusSeconds(60));
                    });
            var agent = agent(tools);
            var request = AgentRequest.builder("lookup")
                .subjectId("alice")
                .tenantId("tenant-a")
                .prepare(tools.prepare("business"))
                .toolContext(Map.of("requestRef", "public-ref", "secret", "never-send", "subjectId", "bob"))
                .build();
            assertThat(agent.answer(request).answer()).contains("alice-1");
            assertThat(agent.answer(request).answer()).contains("alice-2");
            assertThat(resolutions).hasValue(2);
            assertThat(server.calls).hasSize(2).allSatisfy(call -> {
                assertThat(call.body.path("params").path("name").asString()).isEqualTo("lookup");
                assertThat(call.body.path("params").path("_meta").toString())
                    .isEqualTo("{\"requestRef\":\"public-ref\"}");
                assertThat(call.body.toString()).doesNotContain("never-send", "alice-",
                        AgentRequestContext.ADVISOR_CONTEXT_KEY);
            });
            server.awaitClosed(2);
        }
    }

    @Test
    void concurrentTenantsNeverShareCredentialsOrSessions() throws Exception {
        try (var server = new ProtocolServer(); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            server.barrier = new java.util.concurrent.CyclicBarrier(2);
            var tools = new McpAgentTools(new McpClientProperties(Map.of("business", server.connection())),
                    (name, caller) -> new McpAccessToken(caller.tenantId() + "-" + caller.subjectId(),
                            Instant.now().plusSeconds(60)));
            var agent = agent(tools);
            var alice = workers.submit(() -> agent.answer(request(tools, "alice", "tenant-a")).answer());
            var bob = workers.submit(() -> agent.answer(request(tools, "bob", "tenant-b")).answer());
            assertThat(alice.get(6, java.util.concurrent.TimeUnit.SECONDS)).contains("tenant-a-alice")
                .doesNotContain("bob");
            assertThat(bob.get(6, java.util.concurrent.TimeUnit.SECONDS)).contains("tenant-b-bob")
                .doesNotContain("alice");
            assertThat(server.initialized).hasValue(2);
            server.awaitClosed(2);
        }
    }

    @Test
    void eachStreamSubscriptionPreparesAndReleasesItsOwnConnection() throws Exception {
        try (var server = new ProtocolServer()) {
            var tools = tools(server);
            var stream = agent(tools).answerStream(request(tools, "alice", "tenant-a"));
            assertThat(server.initialized).hasValue(0);
            assertThat(stream.collectList().block(Duration.ofSeconds(5))).isNotEmpty();
            assertThat(stream.collectList().block(Duration.ofSeconds(5))).isNotEmpty();
            assertThat(server.initialized).hasValue(2);
            server.awaitClosed(2);
        }
    }

    @Test
    void toolFailureKeepsFailedEvidenceAndClosesConnection() throws Exception {
        try (var server = new ProtocolServer()) {
            server.fail = true;
            var tools = tools(server);
            assertThatThrownBy(() -> agent(tools).answer(request(tools, "alice", "tenant-a"))).isInstanceOfSatisfying(
                    AgentExecutionException.class,
                    error -> assertThat(error.evidence()).singleElement()
                        .satisfies(evidence -> assertThat(evidence.status())
                            .isEqualTo(quick.start.boot.agentplatform.core.EvidenceRecord.Status.FAILED)));
            server.awaitClosed(1);
        }
    }

    @Test
    void modelFailureAndCancellationReleasePreparedConnections() throws Exception {
        try (var server = new ProtocolServer()) {
            var tools = tools(server);
            var model = TestChatModels.create();
            when(model.call(any(Prompt.class))).thenThrow(new IllegalStateException("model failed"));
            assertThatThrownBy(() -> agent(tools, model).answer(request(tools, "alice", "tenant-a")))
                .isInstanceOf(AgentExecutionException.class);
            server.awaitClosed(1);
            var entered = new java.util.concurrent.CountDownLatch(1);
            when(model.stream(any(Prompt.class))).thenAnswer(call -> reactor.core.publisher.Flux.defer(() -> {
                entered.countDown();
                return reactor.core.publisher.Flux.never();
            }));
            var subscription = agent(tools, model).answerStream(request(tools, "alice", "tenant-a")).subscribe();
            try {
                assertThat(entered.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                subscription.dispose();
                org.awaitility.Awaitility.await()
                    .atMost(Duration.ofSeconds(3))
                    .untilAsserted(() -> assertThat(server.closed).hasValue(2));
            }
            finally {
                subscription.dispose();
            }
        }
    }

    @Test
    void discoveryAndPartialPreparationFailuresCloseAlreadyOpenedSessions() throws Exception {
        try (var server = new ProtocolServer()) {
            var properties = new McpClientProperties(
                    Map.of("business", server.connection(), "second", server.connection()));
            var tools = new McpAgentTools(properties, (name, caller) -> {
                if (name.equals("second")) {
                    throw new IllegalStateException("secret-token-and-body");
                }
                return new McpAccessToken("test-token", Instant.now().plusSeconds(60));
            });
            assertThatThrownBy(() -> agent(tools).answer(AgentRequest.builder("lookup")
                .subjectId("alice")
                .prepare(tools.prepare("business", "second"))
                .build())).isInstanceOf(AgentExecutionException.class)
                .hasStackTraceContaining("stage=CREDENTIAL")
                .hasStackTraceContaining("connection=second")
                .hasStackTraceContaining("IllegalStateException")
                .hasStackTraceContaining("McpConnectionException")
                .satisfies(error -> assertThat(stack(error)).doesNotContain("secret-token-and-body"));
            server.awaitClosed(1);
            server.rejectMethod = "tools/list";
            assertThatThrownBy(() -> agent(tools).answer(request(tools, "alice", "tenant-a")))
                .hasStackTraceContaining("stage=DISCOVER");
            server.awaitClosed(2);
        }
    }

    @Test
    void missingPreparationOrTrustedSubjectNeverCallsRemoteService() throws Exception {
        try (var server = new ProtocolServer()) {
            var tools = tools(server);
            assertThatThrownBy(() -> agent(tools).answer(AgentRequest.of("lookup")))
                .hasStackTraceContaining("MCP preparation is required");
            assertThatThrownBy(() -> agent(tools).answer(AgentRequest.builder("lookup")
                .toolContext(Map.of("subjectId", "forged"))
                .prepare(tools.prepare("business"))
                .build())).hasStackTraceContaining("caller subject is required");
            assertThatThrownBy(() -> tools.prepare("unknown")).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> tools.prepare()).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> tools.prepare("business", "business"))
                .isInstanceOf(IllegalArgumentException.class);
            assertThat(server.initialized).hasValue(0);
        }
    }

    @Test
    void metadataWhitelistHonorsTypeAndSizeBoundary() throws Exception {
        try (var server = new ProtocolServer()) {
            var tools = tools(server);
            var agent = agent(tools);
            for (Object value : List.of("a".repeat(512), "b".repeat(513), 42)) {
                agent.answer(AgentRequest.builder("lookup")
                    .subjectId("alice")
                    .prepare(tools.prepare("business"))
                    .toolContext(Map.of("requestRef", value))
                    .build());
            }
            assertThat(server.calls.get(0).body.path("params").path("_meta").path("requestRef").asString())
                .hasSize(512);
            assertThat(server.calls.subList(1, 3))
                .allSatisfy(call -> assertThat(call.body.path("params").path("_meta").isEmpty()).isTrue());
            server.awaitClosed(3);
        }
    }

    @Test
    void redirectDoesNotForwardAuthorizationToAnotherServer() throws Exception {
        try (var server = new ProtocolServer(); var other = new ProtocolServer()) {
            server.redirect = other.connection().baseUrl().resolve("/mcp");
            var tools = tools(server);
            assertThatThrownBy(() -> agent(tools).answer(request(tools, "alice", "tenant-a")))
                .hasStackTraceContaining("stage=INITIALIZE");
            assertThat(other.initialized).hasValue(0);
            assertThat(other.calls).isEmpty();
        }
    }

    @Test
    void cancellingInFlightToolCallClosesSessionWithoutWaitingForBusinessResponse() throws Exception {
        try (var server = new ProtocolServer()) {
            server.holdCall = true;
            var tools = tools(server);
            var subscription = agent(tools).answerStream(request(tools, "alice", "tenant-a")).subscribe();
            try {
                assertThat(server.entered.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                subscription.dispose();
                server.awaitClosed(1);
                assertThat(server.release.getCount()).isEqualTo(1);
            }
            finally {
                server.release.countDown();
                subscription.dispose();
            }
        }
    }

    @Test
    void executionDeadlineClosesPreparedSession() throws Exception {
        try (var server = new ProtocolServer()) {
            var tools = tools(server);
            var model = TestChatModels.create();
            when(model.stream(any(Prompt.class))).thenReturn(reactor.core.publisher.Flux.never());
            assertThatThrownBy(
                    () -> agent(tools, model, Duration.ofSeconds(1)).answerStream(request(tools, "alice", "tenant-a"))
                        .collectList()
                        .block(Duration.ofSeconds(4)))
                .isInstanceOf(AgentExecutionException.class);
            assertThat(server.initialized).hasValue(1);
            server.awaitClosed(1);
        }
    }

    @Test
    void initializationDenialDoesNotFallbackToAnonymousCredentials() throws Exception {
        try (var server = new ProtocolServer()) {
            server.rejectMethod = "initialize";
            var tools = tools(server);
            assertThatThrownBy(() -> agent(tools).answer(request(tools, "alice", "tenant-a")))
                .hasStackTraceContaining("stage=INITIALIZE");
            assertThat(server.calls).isEmpty();
        }
    }

    @Test
    void multipleServicesExposeDistinctNamesAndDefaultMetadataIsEmpty() throws Exception {
        try (var server = new ProtocolServer()) {
            var original = server.connection();
            var connection = new McpClientProperties.Connection(original.baseUrl(), original.endpoint(),
                    original.connectTimeout(), original.requestTimeout(), original.tools(), Set.of());
            var tools = new McpAgentTools(new McpClientProperties(Map.of("first", connection, "second", connection)),
                    (name, caller) -> new McpAccessToken(name + "-token", Instant.now().plusSeconds(60)));
            var model = TestChatModels.create();
            when(model.call(any(Prompt.class))).thenAnswer(call -> {
                var options = (ToolCallingChatOptions) ((Prompt) call.getArgument(0)).getOptions();
                assertThat(options.getToolCallbacks()).extracting(tool -> tool.getToolDefinition().name())
                    .containsExactly("first__lookup", "second__lookup");
                String text = options.getToolCallbacks()
                    .stream()
                    .map(tool -> tool.call("{}", new ToolContext(options.getToolContext())))
                    .collect(java.util.stream.Collectors.joining());
                return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
            });
            var answer = agent(tools, model).answer(AgentRequest.builder("lookup")
                .subjectId("alice")
                .prepare(tools.prepare("first", "second"))
                .toolContext(Map.of("requestRef", "do-not-send"))
                .build());
            assertThat(answer.answer()).contains("first-token", "second-token");
            assertThat(answer.evidence()).hasSize(2);
            assertThat(server.calls)
                .allSatisfy(call -> assertThat(call.body.path("params").path("_meta").isEmpty()).isTrue());
            server.awaitClosed(2);
        }
    }

    private static String stack(Throwable error) {
        var writer = new java.io.StringWriter();
        error.printStackTrace(new java.io.PrintWriter(writer));
        return writer.toString();
    }

    static McpAgentTools tools(ProtocolServer server) {
        return new McpAgentTools(new McpClientProperties(Map.of("business", server.connection())),
                (name, caller) -> new McpAccessToken("test-token", Instant.now().plusSeconds(60)));
    }

    static AgentRequest request(McpAgentTools tools, String subject, String tenant) {
        return AgentRequest.builder("lookup")
            .subjectId(subject)
            .tenantId(tenant)
            .prepare(tools.prepare("business"))
            .build();
    }

    static AgentClient agent(McpAgentTools tools) {
        var model = TestChatModels.create();
        java.util.function.Function<Prompt, ChatResponse> respond = prompt -> {
            var options = (ToolCallingChatOptions) prompt.getOptions();
            assertThat(options.getToolCallbacks()).singleElement()
                .satisfies(tool -> assertThat(tool.getToolDefinition().name()).isEqualTo("business__lookup"));
            String result = options.getToolCallbacks().getFirst().call("{}", new ToolContext(options.getToolContext()));
            return new ChatResponse(List.of(new Generation(new AssistantMessage(result))));
        };
        when(model.call(any(Prompt.class))).thenAnswer(call -> respond.apply(call.getArgument(0)));
        when(model.stream(any(Prompt.class)))
            .thenAnswer(call -> reactor.core.publisher.Flux.just(respond.apply(call.getArgument(0))));
        return agent(tools, model);
    }

    static AgentClient agent(McpAgentTools tools, ChatModel model) {
        return agent(tools, model, Duration.ofSeconds(8));
    }

    static AgentClient agent(McpAgentTools tools, ChatModel model, Duration timeout) {
        var properties = new AgentProperties(2000, 32000, "", timeout, timeout, timeout);
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, properties).create(
                AgentDefinition.builder("mcp", ChatClient.builder(model).build()).toolResolver(tools::resolve).build());
    }

    static final class ProtocolServer implements AutoCloseable {

        final HttpServer server;

        final java.util.concurrent.ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

        final ObjectMapper json = new ObjectMapper();

        final List<Call> calls = new CopyOnWriteArrayList<>();

        final AtomicInteger closed = new AtomicInteger();

        final AtomicInteger initialized = new AtomicInteger();

        volatile java.util.concurrent.CyclicBarrier barrier;

        volatile boolean fail;

        volatile String rejectMethod;

        volatile URI redirect;

        volatile boolean holdCall;

        final java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);

        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);

        ProtocolServer() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(workers);
            server.createContext("/mcp", this::handle);
            server.start();
        }

        McpClientProperties.Connection connection() {
            return new McpClientProperties.Connection(URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                    "/mcp", Duration.ofSeconds(2), Duration.ofSeconds(3), Set.of("lookup"), Set.of("requestRef"));
        }

        void awaitClosed(int count) {
            org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(3))
                .untilAsserted(() -> assertThat(closed).hasValue(count));
        }

        void handle(HttpExchange exchange) throws java.io.IOException {
            try {
                if ("DELETE".equals(exchange.getRequestMethod())) {
                    closed.incrementAndGet();
                    exchange.sendResponseHeaders(200, -1);
                    return;
                }
                if (!"POST".equals(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(405, -1);
                    return;
                }
                if (redirect != null) {
                    exchange.getResponseHeaders().set("Location", redirect.toString());
                    exchange.sendResponseHeaders(307, -1);
                    return;
                }
                var body = json.readTree(exchange.getRequestBody());
                if (!body.has("id")) {
                    exchange.sendResponseHeaders(202, -1);
                    return;
                }
                if (body.path("method").asString().equals(rejectMethod)) {
                    exchange.sendResponseHeaders(403, -1);
                    return;
                }
                var result = switch (body.path("method").asString()) {
                    case "initialize" -> {
                        exchange.getResponseHeaders().set("Mcp-Session-Id", "session-" + initialized.incrementAndGet());
                        yield json.readTree(
                                "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"test\",\"version\":\"1\"}}");
                    }
                    case "tools/list" -> json.readTree(
                            "{\"tools\":[{\"name\":\"lookup\",\"description\":\"lookup\",\"inputSchema\":{\"type\":\"object\"}},{\"name\":\"hidden\",\"description\":\"hidden\",\"inputSchema\":{\"type\":\"object\"}}]}");
                    case "tools/call" -> {
                        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
                        String identity = authorization == null
                                ? exchange.getRequestHeaders().getFirst("X-Enterprise-User") : authorization;
                        calls.add(new Call(authorization, body));
                        entered.countDown();
                        if (holdCall) {
                            try {
                                release.await(8, java.util.concurrent.TimeUnit.SECONDS);
                            }
                            catch (InterruptedException error) {
                                Thread.currentThread().interrupt();
                            }
                        }
                        if (barrier != null) {
                            try {
                                barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
                            }
                            catch (Exception error) {
                                throw new java.io.IOException(error);
                            }
                        }
                        yield json.valueToTree(
                                Map.of("content", List.of(Map.of("type", "text", "text", identity)), "isError", fail));
                    }
                    default -> json.createObjectNode();
                };
                byte[] bytes = json.writeValueAsBytes(Map.of("jsonrpc", "2.0", "id", body.get("id"), "result", result));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
            finally {
                exchange.close();
            }
        }

        public void close() {
            release.countDown();
            server.stop(0);
            workers.shutdownNow();
        }

        record Call(String authorization, tools.jackson.databind.JsonNode body) {
        }

    }

}
