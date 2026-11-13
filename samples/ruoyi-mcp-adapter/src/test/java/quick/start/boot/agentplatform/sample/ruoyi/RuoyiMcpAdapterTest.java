package quick.start.boot.agentplatform.sample.ruoyi;

import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.ToolEvidence;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RuoyiMcpAdapterTest {

    private static final BusinessServer BUSINESS = new BusinessServer();

    private static final java.nio.file.Path DELEGATIONS = DelegationTestSupport.create();

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("sample.ruoyi.base-url", () -> "http://127.0.0.1:" + BUSINESS.server.getAddress().getPort());
        registry.add("agent.platform.mcp.adapter.delegations-file", DELEGATIONS::toString);
    }

    @BeforeEach
    void reset() {
        BUSINESS.requests.clear();
        BUSINESS.httpStatus = 200;
        BUSINESS.identityResponses = false;
        BUSINESS.overlap = null;
        BUSINESS.body = "{\"code\":200,\"data\":[{\"deptId\":\"100\",\"parentId\":0,\"deptName\":\"研发部\",\"status\":\"0\",\"phone\":\"private-phone\",\"email\":\"private-email\"}]}";
    }

    @AfterAll
    static void close() {
        BUSINESS.server.stop(0);
    }

    @Test
    void unauthenticatedMcpRequestsAreRejectedBeforeDispatch() throws Exception {
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"ruoyi_list_departments\",\"arguments\":{}}}"))
            .build();
        var response = java.net.http.HttpClient.newHttpClient()
            .send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(BUSINESS.requests).isEmpty();
    }

    @Test
    void forgedMetaCannotSwitchTheBusinessUser() {
        BUSINESS.identityResponses = true;
        try (var client = McpAgentProbe.connect(port, "sample-mcp-bob-token")) {
            var result = client.callTool(McpSchema.CallToolRequest.builder("ruoyi_list_departments")
                .arguments(Map.of())
                .meta(Map.of("subject", "alice", "userId", "admin", "authorization", "Bearer sample-only-token"))
                .build());
            assertThat(result.isError()).isFalse();
            assertThat(result.content().toString()).contains("bob-department").doesNotContain("alice-department");
            assertThat(BUSINESS.requests).singleElement()
                .satisfies(request -> assertThat(request.authorization()).isEqualTo("Bearer bob-business-token"));
        }
    }

    @Test
    void concurrentAgentsUseTheirOwnBusinessCredentials() throws Exception {
        BUSINESS.identityResponses = true;
        BUSINESS.overlap = new java.util.concurrent.CyclicBarrier(2);
        try (var aliceModel = new McpAgentProbe("business__ruoyi_list_departments", "{}");
                var bobModel = new McpAgentProbe("business__ruoyi_list_departments", "{}");
                var workers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var first = workers.submit(() -> aliceModel.managedAnswer(port, DelegationTestSupport.TOKEN,
                    "ruoyi_list_departments", "alice"));
            var second = workers
                .submit(() -> bobModel.managedAnswer(port, "sample-mcp-bob-token", "ruoyi_list_departments", "bob"));
            assertThat(first.get(15, java.util.concurrent.TimeUnit.SECONDS).answer()).contains("alice-department")
                .doesNotContain("bob-department");
            assertThat(second.get(15, java.util.concurrent.TimeUnit.SECONDS).answer()).contains("bob-department")
                .doesNotContain("alice-department");
            assertThat(aliceModel.requests.toString() + bobModel.requests).doesNotContain("sample-only-token",
                    "bob-business-token", DelegationTestSupport.TOKEN);
        }
        assertThat(BUSINESS.requests).hasSize(2);
    }

    @Test
    void businessPermissionDenialRemainsFailedPlatformEvidence() throws Exception {
        BUSINESS.identityResponses = true;
        try (var model = new McpAgentProbe("business__ruoyi_list_departments", "{}")) {
            assertThatThrownBy(
                    () -> model.managedAnswer(port, "sample-mcp-denied-token", "ruoyi_list_departments", "denied"))
                .isInstanceOfSatisfying(AgentExecutionException.class, error -> {
                    assertThat(error.evidence()).singleElement()
                        .satisfies(evidence -> assertThat(evidence.status()).isEqualTo(EvidenceRecord.Status.FAILED));
                });
            assertThat(BUSINESS.requests).singleElement()
                .satisfies(request -> assertThat(request.authorization()).isEqualTo("Bearer denied-business-token"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "unknown-token", "sample-mcp-expired-token", "sample-only-token" })
    void invalidExpiredOrBusinessTokensCannotAuthenticateToMcp(String token) throws Exception {
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Authorization", "Bearer " + token)
            .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{}"))
            .build();
        assertThat(java.net.http.HttpClient.newHttpClient()
            .send(request, java.net.http.HttpResponse.BodyHandlers.discarding())
            .statusCode()).isEqualTo(401);
        assertThat(BUSINESS.requests).isEmpty();
    }

    @Test
    void officialMcpServerDiscoversOnlyTheTwoBusinessTools() {
        try (var client = McpAgentProbe.connect(port)) {
            var tools = client.listTools().tools();
            assertThat(tools).extracting(McpSchema.Tool::name)
                .containsExactlyInAnyOrder("ruoyi_list_departments", "ruoyi_get_department");
            assertThat(tools.toString()).doesNotContain("authorization", "clientId", "baseUrl", "sample-only-token",
                    "context");
            assertThat(BUSINESS.requests).isEmpty();
        }
    }

    @Test
    void modelToolLoopTraversesMcpAndRestAndRecordsGovernedEvidence() throws Exception {
        try (var client = McpAgentProbe.connect(port);
                var model = new McpAgentProbe("ruoyi_list_departments", "{\"deptName\":\"研发 A&B\"}")) {
            var answer = model.agent(client, "ruoyi_list_departments").answer(AgentRequest.of("查询研发部门"));
            assertThat(answer.executionId()).isNotBlank();
            assertThat(answer.answer()).contains("研发部");
            assertThat(answer.evidenceStatus()).isEqualTo(AnswerEvidenceStatus.TOOL_RESULT_AVAILABLE);
            assertThat(answer.evidence()).singleElement().isInstanceOfSatisfying(ToolEvidence.class, evidence -> {
                assertThat(evidence.tool()).isEqualTo("ruoyi_list_departments");
                assertThat(evidence.arguments()).containsEntry("deptName", "研发 A&B");
                assertThat(evidence.status()).isEqualTo(EvidenceRecord.Status.SUCCEEDED);
            });
            assertThat(model.requests).hasSize(2);
            assertThat(model.requests.getFirst().path("tools")).hasSize(1);
            assertThat(model.requests.getLast().path("messages").toString()).contains("研发部")
                .doesNotContain("sample-only-token", "private-phone", "private-email");
            assertThat(new ObjectMapper().writeValueAsString(answer.evidence())).doesNotContain("sample-only-token",
                    "private-phone", "private-email");
            assertThat(BUSINESS.requests).singleElement().satisfies(request -> {
                assertThat(request.method()).isEqualTo("GET");
                assertThat(request.path()).isEqualTo("/system/dept/list");
                assertThat(URLDecoder.decode(request.query(), StandardCharsets.UTF_8)).isEqualTo("deptName=研发 A&B");
                assertThat(request.authorization()).isEqualTo("Bearer sample-only-token");
                assertThat(request.clientId()).isEqualTo("trusted-client");
            });
        }
    }

    @Test
    void departmentDetailUsesTheExistingReadOnlyEndpoint() {
        BUSINESS.body = "{\"code\":200,\"data\":{\"deptId\":\"1761000000000000103\",\"deptName\":\"研发部\"}}";
        try (var client = McpAgentProbe.connect(port)) {
            var result = client.callTool(McpSchema.CallToolRequest.builder("ruoyi_get_department")
                .arguments(Map.of("deptId", 1761000000000000103L))
                .build());
            assertThat(result.isError()).isFalse();
            assertThat(result.content().toString()).contains("1761000000000000103", "研发部");
            assertThat(BUSINESS.requests).singleElement()
                .satisfies(request -> assertThat(request.path()).isEqualTo("/system/dept/1761000000000000103"));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 401, 403, 500 })
    void http200BusinessFailuresBecomeFailedExecutionAndEvidence(int code) throws Exception {
        BUSINESS.body = "{\"code\":" + code + ",\"msg\":\"private-server-message\",\"data\":null}";
        try (var client = McpAgentProbe.connect(port); var model = new McpAgentProbe("ruoyi_list_departments", "{}")) {
            assertThatThrownBy(() -> model.agent(client, "ruoyi_list_departments").answer(AgentRequest.of("查询部门")))
                .isInstanceOfSatisfying(AgentExecutionException.class, error -> {
                    assertThat(error.executionId()).isNotBlank();
                    assertThat(error.evidence()).singleElement()
                        .satisfies(evidence -> assertThat(evidence.status()).isEqualTo(EvidenceRecord.Status.FAILED));
                    assertThat(error.evidence().toString()).doesNotContain("private-server-message",
                            "sample-only-token");
                });
            assertThat(model.requests).hasSize(1);
            assertThat(BUSINESS.requests).hasSize(1);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 302, 403, 500 })
    void httpFailuresDoNotReturnSuccessOrRawResponse(int status) {
        BUSINESS.httpStatus = status;
        BUSINESS.body = "private-server-message";
        try (var client = McpAgentProbe.connect(port)) {
            var result = client
                .callTool(McpSchema.CallToolRequest.builder("ruoyi_list_departments").arguments(Map.of()).build());
            assertThat(result.isError()).isTrue();
            assertThat(result.content().toString()).doesNotContain("private-server-message", "sample-only-token");
            assertThat(BUSINESS.requests).hasSize(1);
        }
    }

    @Test
    void invalidIdNeverReachesBusinessService() {
        try (var client = McpAgentProbe.connect(port)) {
            var result = client.callTool(
                    McpSchema.CallToolRequest.builder("ruoyi_get_department").arguments(Map.of("deptId", 0)).build());
            assertThat(result.isError()).isTrue();
            assertThat(BUSINESS.requests).isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "{}", "{\"code\":200}", "{\"code\":200,\"data\":null}", "{\"code\":200,\"data\":{}}",
            "{\"code\":200,\"data\":[{}]}" })
    void malformedResponsesAreErrors(String body) {
        BUSINESS.body = body;
        try (var client = McpAgentProbe.connect(port)) {
            assertThat(client
                .callTool(McpSchema.CallToolRequest.builder("ruoyi_list_departments").arguments(Map.of()).build())
                .isError()).isTrue();
        }
    }

    @Test
    void limitedListReportsTruncationAndNeverIncludesUnselectedFields() throws Exception {
        var json = new ObjectMapper();
        BUSINESS.body = json.writeValueAsString(Map.of("code", 200, "data",
                IntStream.range(0, 51)
                    .mapToObj(i -> Map.of("deptId", i + 1, "deptName", "dept-" + i, "phone", "private-phone"))
                    .toList()));
        try (var client = McpAgentProbe.connect(port)) {
            var result = client
                .callTool(McpSchema.CallToolRequest.builder("ruoyi_list_departments").arguments(Map.of()).build());
            assertThat(result.isError()).isFalse();
            String text = ((McpSchema.TextContent) result.content().getFirst()).text();
            JsonNode data = json.readTree(text);
            assertThat(data.path("departments")).hasSize(50);
            assertThat(data.path("total").asInt()).isEqualTo(51);
            assertThat(data.path("truncated").asBoolean()).isTrue();
            assertThat(text).doesNotContain("private-phone");
        }
    }

    private record RecordedRequest(String method, String path, String query, String authorization, String clientId) {
    }

    private static final class BusinessServer {

        final HttpServer server;

        final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();

        volatile String body;

        volatile int httpStatus;

        volatile boolean identityResponses;

        volatile java.util.concurrent.CyclicBarrier overlap;

        BusinessServer() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            }
            catch (IOException error) {
                throw new IllegalStateException(error);
            }
            server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/system/dept", exchange -> {
                requests.add(new RecordedRequest(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                        exchange.getRequestURI().getRawQuery(), exchange.getRequestHeaders().getFirst("Authorization"),
                        exchange.getRequestHeaders().getFirst("clientid")));
                if (overlap != null) {
                    try {
                        overlap.await(4, java.util.concurrent.TimeUnit.SECONDS);
                    }
                    catch (Exception error) {
                        throw new IllegalStateException("Concurrent requests did not overlap", error);
                    }
                }
                String response = body;
                if (identityResponses) {
                    String authorization = exchange.getRequestHeaders().getFirst("Authorization");
                    response = "Bearer denied-business-token".equals(authorization) ? "{\"code\":403}"
                            : "{\"code\":200,\"data\":[{\"deptId\":1,\"deptName\":\""
                                    + ("Bearer bob-business-token".equals(authorization) ? "bob" : "alice")
                                    + "-department\"}]}";
                }
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.getResponseHeaders().set("Location", "/should-never-follow");
                exchange.sendResponseHeaders(httpStatus, bytes.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.start();
        }

    }

}
