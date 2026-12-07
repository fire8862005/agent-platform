package quick.start.boot.agentplatform.demo;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import static org.assertj.core.api.Assertions.assertThat;

/** 用确定性的 Ollama 协议替身验证真实 Spring AI 自动工具循环，不依赖模型随机决策。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate
@org.springframework.test.context.ActiveProfiles({ "strict-evidence", "runtime-examples" })
@org.junit.jupiter.api.extension.ExtendWith(OutputCaptureExtension.class)
class AgentFlowTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Queue<String> RESPONSES = new ConcurrentLinkedQueue<>();

    private static final List<JsonNode> REQUESTS = new CopyOnWriteArrayList<>();

    private static final AtomicInteger REMOTE_CALLS = new AtomicInteger();

    private static final HttpServer PROVIDER = startProvider();

    private static volatile CountDownLatch STREAM_TAIL_GATE;

    @LocalServerPort
    int port;

    @Autowired
    TestRestTemplate http;

    @Autowired
    io.micrometer.core.instrument.MeterRegistry meters;

    @Autowired
    io.micrometer.observation.ObservationRegistry observations;

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    quick.start.boot.agentplatform.springai.AgentToolResolver tools;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    org.springframework.ai.embedding.EmbeddingModel embeddingModel;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.ollama.base-url", AgentFlowTest::baseUrl);
        registry.add("sample.remote-base-url", AgentFlowTest::baseUrl);
    }

    private static String baseUrl() {
        return "http://127.0.0.1:" + PROVIDER.getAddress().getPort();
    }

    @BeforeEach
    void reset() {
        org.mockito.Mockito
            .when(embeddingModel
                .embed(org.mockito.ArgumentMatchers.any(org.springframework.ai.document.Document.class)))
            .thenReturn(new float[] { 1, 0 });
        org.mockito.Mockito.when(embeddingModel.embed(org.mockito.ArgumentMatchers.anyString()))
            .thenReturn(new float[] { 1, 0 });
        org.mockito.Mockito.when(embeddingModel.embed("你好")).thenReturn(new float[] { 0, 1 });
        RESPONSES.clear();
        REQUESTS.clear();
        REMOTE_CALLS.set(0);
        STREAM_TAIL_GATE = null;
    }

    @AfterAll
    static void stop() {
        PROVIDER.stop(0);
    }

    @ParameterizedTest
    @ValueSource(strings = { "crm.customer.query", "legacy.customer.query" })
    void actualToolLoopReturnsResultToModelButDoesNotPublishRawEvidence(String tool) throws Exception {
        RESPONSES.add(toolCall(tool, "C1001"));
        RESPONSES.add(answer("客户查询完成"));
        var result = ask();
        assertThat(result.path("evidenceStatus").asString()).isEqualTo("TOOL_RESULT_AVAILABLE");
        assertThat(result.path("executionId").asString()).isNotBlank();
        assertThat(result.path("notice").asString()).contains("尚未逐项校验");
        assertThat(result.has("evidence")).isFalse();
        assertThat(result.toString()).doesNotContain("C1001");
        assertThat(REQUESTS).hasSize(2);
        assertThat(REQUESTS.get(0).path("tools").toString()).contains("crm.customer.query", "legacy.customer.query");
        assertThat(REQUESTS.get(1).path("messages").toString()).contains("tool", "C1001");
        assertThat(REMOTE_CALLS.get()).isEqualTo(tool.startsWith("legacy") ? 1 : 0);
        assertThat(meters.find("agent.execution").tag("mode", "sync").tag("outcome", "succeeded").timer()).isNotNull();
        assertThat(meters.find("gen_ai.client.operation").timers()).isNotEmpty();
        assertThat(meters.find("spring.ai.tool").timers()).isNotEmpty();
    }

    @Test
    void publicChatDoesNotUseClientToolGroupAsServerContext() throws Exception {
        RESPONSES.add(answer("hello"));
        var response = http.postForEntity("/api/agent", Map.of("message", "hello", "toolGroup", "local"),
                JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(REQUESTS).hasSize(1);
        var captured = org.mockito.ArgumentCaptor
            .forClass(quick.start.boot.agentplatform.springai.AgentToolRequest.class);
        org.mockito.Mockito.verify(tools).resolve(captured.capture());
        assertThat(captured.getValue().context()).doesNotContainKey("toolGroup");
    }

    @Test
    void runtimeExampleRoutesToolsAndPoliciesByAgentId() throws Exception {
        RESPONSES.add(toolCall("crm.customer.query", "C1001"));
        RESPONSES.add(answer("客户查询完成"));
        var customer = http.postForObject("/api/examples/runtime/customer", Map.of("message", "查询 C1001"),
                JsonNode.class);
        assertThat(customer.path("evidenceStatus").asString()).isEqualTo("TOOL_RESULT_AVAILABLE");
        assertThat(customer.path("evidence").get(0).path("tool").asString()).isEqualTo("crm.customer.query");
        assertThat(REQUESTS.getFirst().path("tools").toString()).contains("crm.customer.query")
            .doesNotContain("legacy.customer.query");

        RESPONSES.add(answer("你好"));
        var assistant = http.postForObject("/api/examples/runtime/assistant", Map.of("message", "你好"), JsonNode.class);
        assertThat(assistant.path("evidenceStatus").asString()).isEqualTo("NO_SOURCE");
        assertThat(assistant.path("answer").asString()).isEqualTo("你好");
        assertThat(assistant.path("evidence")).isEmpty();
        assertThat(REQUESTS.getLast().path("tools")).isEmpty();
        assertThat(customer.path("executionId").asString()).isNotEqualTo(assistant.path("executionId").asString());
    }

    @Test
    void runtimeExampleStreamingUsesItsExplicitTextPolicy() throws Exception {
        RESPONSES.add(answer("没有查询的客户信息"));
        var blocked = http.postForEntity("/api/examples/runtime/customer/stream", Map.of("message", "你好"),
                String.class);
        assertThat(blocked.getBody()).contains("event:start", "event:complete", "本次没有取得工具查询结果")
            .doesNotContain("event:delta", "event:error", "没有查询的客户信息");

        RESPONSES.add(answer("通用问答"));
        var allowed = http.postForEntity("/api/examples/runtime/assistant/stream", Map.of("message", "你好"),
                String.class);
        assertThat(allowed.getBody()).contains("event:start", "event:delta", "event:complete", "通用问答")
            .doesNotContain("event:error");
    }

    @Test
    void runtimeExampleNativeResponseDoesNotApplyTextPolicy() throws Exception {
        RESPONSES.add(answer("原生响应"));
        var response = http.postForEntity("/api/examples/runtime/customer/native", Map.of("message", "你好"),
                JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().path("result").path("output").path("text").asString()).isEqualTo("原生响应");
        assertThat(response.getBody().has("evidenceStatus")).isFalse();
        assertThat(REQUESTS.getFirst().path("tools").toString()).contains("crm.customer.query")
            .doesNotContain("legacy.customer.query");
    }

    @Test
    void runtimeExampleReportsUnknownAgentWithoutCallingModel() {
        var response = http.postForEntity("/api/examples/runtime/missing", Map.of("message", "你好"), JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(404);
        assertThat(response.getBody().path("code").asString()).isEqualTo("AGENT_NOT_FOUND");
        assertThat(response.getBody().hasNonNull("executionId")).isFalse();
        assertThat(REQUESTS).isEmpty();
    }

    @Test
    void coordinatorExampleCompletesTheParentAndChildToolLoops() throws Exception {
        RESPONSES.add(toolCall("delegate_customer_query", "C1001"));
        RESPONSES.add(toolCall("crm.customer.query", "C1001"));
        RESPONSES.add(answer("子助手已查询 C1001"));
        RESPONSES.add(answer("协调助手汇总完成"));
        var response = http.postForEntity("/api/examples/runtime/coordinator", Map.of("message", "查询客户 C1001"),
                JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().path("answer").asString()).isEqualTo("协调助手汇总完成");
        assertThat(response.getBody().path("evidenceStatus").asString()).isEqualTo("NO_SOURCE");
        assertThat(REQUESTS).hasSize(4);
        assertThat(REQUESTS.get(0).path("tools").toString()).contains("delegate_customer_query")
            .doesNotContain("crm.customer.query", "legacy.customer.query");
        assertThat(REQUESTS.get(1).path("tools").toString()).contains("crm.customer.query")
            .doesNotContain("delegate_customer_query", "legacy.customer.query");
        assertThat(REQUESTS.get(2).path("messages").toString()).contains("tool", "C1001");
        assertThat(REQUESTS.get(3).path("messages").toString()).contains("子助手已查询 C1001");
        assertThat(REMOTE_CALLS).hasValue(0);
    }

    @Test
    void runtimeNativeStreamKeepsToolManagementWithoutTextPolicy() throws Exception {
        RESPONSES.add(toolCall("crm.customer.query", "C1001"));
        RESPONSES.add(answer("原生托管流正文"));
        var response = http.postForEntity("/api/examples/runtime/customer/native/stream", Map.of("message", "查询客户"),
                String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains("data:", "原生托管流正文", "metadata")
            .doesNotContain("event:start", "event:complete", "evidenceStatus");
        assertThat(REQUESTS).hasSize(2);
        assertThat(REQUESTS.getFirst().path("tools").toString()).contains("crm.customer.query")
            .doesNotContain("legacy.customer.query");
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "/stream" })
    void runtimeLifecycleExampleLogsTheResultAndClosesAfterCompletion(String suffix, CapturedOutput output)
            throws Exception {
        RESPONSES.add(answer("生命周期回答"));
        var response = http.postForEntity("/api/examples/runtime/assistant/lifecycle" + suffix, Map.of("message", "你好"),
                String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains("生命周期回答");
        assertThat(output.getAll())
            .contains("demo.task.started", "demo.task.result", "demo.task.completed", "demo.task.closed")
            .doesNotContain("demo.task.failed", "demo.task.cancelled");
    }

    @Test
    void runtimeLifecycleExampleClosesOnToolFailure(CapturedOutput output) throws Exception {
        RESPONSES.add(toolCall("crm.customer.query", "unknown"));
        var response = http.postForEntity("/api/examples/runtime/customer/lifecycle", Map.of("message", "查询客户"),
                JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody().path("executionId").asString()).isNotBlank();
        assertThat(output.getAll()).contains("demo.task.started", "demo.task.failed", "demo.task.closed")
            .doesNotContain("demo.task.result", "demo.task.completed");
    }

    @Test
    void ragSourcesAreSerializedAndRemainIsolatedFromTheNextRequest(CapturedOutput output) throws Exception {
        RESPONSES.add(answer("可以在七天内申请退货"));
        var response = http.postForEntity("/api/examples/rag", Map.of("message", "如何退货"), JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        var result = response.getBody();
        assertThat(result.path("evidenceStatus").asString()).isEqualTo("RETRIEVAL_SOURCE_AVAILABLE");
        assertThat(result.path("evidence").size()).isEqualTo(1);
        var source = result.path("evidence").get(0);
        assertThat(source.path("kind").asString()).isEqualTo("RETRIEVAL_SOURCE");
        assertThat(source.path("knowledgeBaseId").asString()).isEqualTo("demo-support");
        assertThat(source.path("metadata").path("title").asString()).isEqualTo("演示售后手册");
        assertThat(source.has("text")).isFalse();
        assertThat(REQUESTS.getFirst().path("messages").toString()).contains("收货后七天内");
        assertThat(REQUESTS.getFirst().path("tools").isEmpty()).isTrue();
        assertThat(output.getAll()).contains("toolCount=0 retrievalSourceCount=1");

        RESPONSES.add(answer("普通问候"));
        var next = http.postForObject("/api/examples/rag", Map.of("message", "你好"), JsonNode.class);
        assertThat(next.path("evidenceStatus").asString()).isEqualTo("BLOCKED");
        assertThat(next.path("evidence")).isEmpty();
        assertThat(next.path("executionId").asString()).isNotEqualTo(result.path("executionId").asString());
    }

    @Test
    void strictRagStreamPublishesTheAnswerWithoutSerializingSourceEvidence() throws Exception {
        RESPONSES.add(answer("退款按原渠道退回"));
        var response = http.postForEntity("/api/examples/rag/stream", Map.of("message", "退款如何处理"), String.class);
        assertThat(response.getBody()).contains("event:start", "event:delta", "event:complete", "退款按原渠道退回")
            .doesNotContain("event:error", "RETRIEVAL_SOURCE_AVAILABLE", "demo-support", "evidence");
    }

    @Test
    void modelFailureDoesNotExposeRetrievedSourcesInHttpError() throws Exception {
        RESPONSES.add(toolCall("unregistered.tool", "C1001"));
        var response = http.postForEntity("/api/examples/rag", Map.of("message", "如何退货"), JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody().path("executionId").asString()).isNotBlank();
        assertPublicExecutionFailure(response.getBody());
    }

    @Test
    void actuatorExposesMetadataMetricsWithoutBusinessContent() {
        var health = http.getForEntity("/actuator/health", JsonNode.class);
        assertThat(health.getStatusCode().value()).isEqualTo(200);
        assertThat(health.getBody().path("status").asString()).isEqualTo("UP");
        assertThat(http.getForEntity("/actuator/metrics", JsonNode.class).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void syncFailureBeforeToolExecutionReturnsSearchableExecutionId() throws Exception {
        RESPONSES.add(toolCall("unregistered.tool", "C1001"));
        var result = http.postForEntity("/api/agent", Map.of("message", "查询客户"), JsonNode.class);
        assertThat(result.getStatusCode().value()).isEqualTo(500);
        assertThat(result.getBody().path("executionId").asString()).isNotBlank();
        assertThat(result.getBody().toString()).doesNotContain("unregistered.tool");
    }

    @Test
    void streamingNativeObservationsRemainChildrenOfTheAgentExecution() throws Exception {
        var completed = new CopyOnWriteArrayList<io.micrometer.observation.Observation.Context>();
        observations.observationConfig()
            .observationHandler(
                    new io.micrometer.observation.ObservationHandler<io.micrometer.observation.Observation.Context>() {
                        @Override
                        public boolean supportsContext(io.micrometer.observation.Observation.Context context) {
                            return true;
                        }

                        @Override
                        public void onStop(io.micrometer.observation.Observation.Context context) {
                            completed.add(context);
                        }
                    });
        RESPONSES.add(toolCall("crm.customer.query", "C1001"));
        RESPONSES.add(answer("查询完成"));
        var response = http.postForEntity("/api/agent/stream", Map.of("message", "查询客户 C1001"), String.class);
        assertThat(response.getBody()).contains("查询完成");
        var execution = completed.stream()
            .filter(ctx -> ctx.getName().equals("agent.execution"))
            .findFirst()
            .orElseThrow();
        var nativeCalls = completed.stream()
            .filter(ctx -> ctx.getName().equals("gen_ai.client.operation") || ctx.getName().equals("spring.ai.tool"))
            .toList();
        assertThat(nativeCalls).isNotEmpty();
        for (var context : nativeCalls) {
            var parent = context.getParentObservation();
            while (parent != null && !parent.getContextView().getName().equals("agent.execution")) {
                parent = parent.getContextView().getParentObservation();
            }
            assertThat(parent).as("%s 应关联问答执行", context.getName()).isNotNull();
            assertThat(parent.getContextView()).isSameAs(execution);
        }
    }

    @Test
    void directEndpointsUseTheRegisteredTools() {
        var local = http.getForObject("/api/tools/local-customer/C1001", JsonNode.class);
        var remote = http.getForObject("/api/tools/remote-customer/C1001", JsonNode.class);
        assertThat(local.path("executionId").asString()).isNotBlank();
        assertThat(remote.path("executionId").asString()).isNotBlank();
        assertThat(local.path("evidence").get(0).path("tool").asString()).isEqualTo("crm.customer.query");
        assertThat(remote.path("evidence").get(0).path("tool").asString()).isEqualTo("legacy.customer.query");
        assertThat(local.path("evidence").get(0).path("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(remote.path("evidence").get(0).path("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(REMOTE_CALLS.get()).isEqualTo(1);
        assertThat(REQUESTS).isEmpty();
    }

    @Test
    void directEndpointsReturnExecutionErrorsWithoutPublishingFailedEvidence() {
        for (String path : List.of("/api/tools/local-customer/unknown", "/api/tools/remote-customer/missing")) {
            var response = http.getForEntity(path, JsonNode.class);
            assertThat(response.getStatusCode().value()).isEqualTo(500);
            assertPublicExecutionFailure(response.getBody());
            assertThat(response.getBody().toString()).doesNotContain("secret-database-password");
        }
    }

    @Test
    void nativeResponseAndEntityExamplesRetainTheirResultTypesWithoutStrictTextPolicy() throws Exception {
        RESPONSES.add(answer("原生回答"));
        var response = http.postForEntity("/api/examples/native/response", Map.of("message", "问候"), JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().path("executionId").asString()).isNotBlank();
        assertThat(response.getBody().path("value").path("metadata").isObject()).isTrue();
        assertThat(response.getBody().path("value").path("result").path("output").path("text").asString())
            .isEqualTo("原生回答");
        assertThat(response.getBody().path("evidence").isEmpty()).isTrue();
        RESPONSES.add(answer("{\"title\":\"摘要\",\"summary\":\"业务内容\"}"));
        var entity = http.postForEntity("/api/examples/native/entity", Map.of("message", "概括业务内容"), JsonNode.class);
        assertThat(entity.getStatusCode().value()).isEqualTo(200);
        assertThat(entity.getBody().path("value").path("title").asString()).isEqualTo("摘要");
        assertThat(entity.getBody().path("value").path("summary").asString()).isEqualTo("业务内容");
        assertThat(REQUESTS)
            .allSatisfy(request -> assertThat(request.path("tools").isMissingNode() || request.path("tools").isEmpty())
                .isTrue());
    }

    @Test
    void nativeStreamExamplePreservesResponsesWithoutTextProtocolOrEvidenceFiltering() throws Exception {
        RESPONSES.add(answer("原生流正文"));
        var response = http.postForEntity("/api/examples/native/stream", Map.of("message", "问候"), String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains("data:", "原生流正文", "metadata")
            .doesNotContain("event:start", "event:complete", "BLOCKED");
    }

    @Test
    void customSseExampleReusesDeliveryWithBusinessEventNamesAndPayload() throws Exception {
        RESPONSES.add(toolCall("crm.customer.query", "C1001"));
        RESPONSES.add(answer("业务流正文"));
        var response = http.postForEntity("/api/examples/text/custom-stream", Map.of("message", "查询客户"), String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains("event:ready", "event:content", "event:finished", "requestId", "业务流正文")
            .doesNotContain("event:start", "event:complete", "event:problem", "evidence", "TOOL_RESULT_AVAILABLE");
        assertThat(REQUESTS).hasSize(2);
    }

    @Test
    void customSseFailureUsesSafeNoticeAndDoesNotBecomeACompletedBusinessEvent() throws Exception {
        RESPONSES.add(toolCall("legacy.customer.query", "missing"));
        var response = http.postForEntity("/api/examples/text/custom-stream", Map.of("message", "查询客户"), String.class);
        assertThat(response.getBody()).contains("event:ready", "event:problem", "requestId", "notice")
            .doesNotContain("event:finished", "secret-database-password", "evidence", "FAILED");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({ "callback,crm.customer.query,1", "provider,legacy.customer.query,1",
            "selected,crm.customer.query,2" })
    void nativeToolExamplesUseSelectedOrWrappedCallbacks(String example, String tool, int toolCount) throws Exception {
        RESPONSES.add(toolCall(tool, "C1001"));
        RESPONSES.add(answer("原生工具调用结束"));
        var response = http.postForEntity("/api/examples/tools/" + example, Map.of("message", "查询客户 C1001"),
                JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().path("evidence").size()).isEqualTo(1);
        assertThat(response.getBody().path("evidence").get(0).path("tool").asString()).isEqualTo(tool);
        assertThat(REQUESTS.getFirst().path("tools").size()).isEqualTo(toolCount);
        assertThat(REQUESTS).hasSize(2);
    }

    @Test
    void configuredTextExampleUsesHistoryRequestOptionsAndConversationMemory() throws Exception {
        RESPONSES.add(answer("第一次会话回答"));
        var first = http.postForEntity("/api/examples/text/configured",
                Map.of("message", "继续回答", "conversationId", "conversation-a", "memoryConversationId", "memory-a",
                        "history", List.of(Map.of("user", "历史问题", "assistant", "历史回答"))),
                JsonNode.class);
        assertThat(first.getStatusCode().value()).isEqualTo(200);
        assertThat(first.getBody().path("answer").asString()).contains("没有取得工具查询结果");
        assertThat(REQUESTS.getFirst().path("messages").toString()).contains("历史问题", "历史回答", "继续回答", "结合会话内容");
        assertThat(REQUESTS.getFirst().path("options").path("temperature").asDouble()).isEqualTo(0.1);
        assertThat(REQUESTS.getFirst().path("options").path("num_predict").asInt()).isEqualTo(256);
        RESPONSES.add(answer("第二次会话回答"));
        http.postForEntity("/api/examples/text/configured",
                Map.of("message", "追问", "conversationId", "conversation-b", "memoryConversationId", "memory-a"),
                JsonNode.class);
        assertThat(REQUESTS.get(1).path("messages").toString()).contains("本次没有取得工具查询结果", "追问")
            .doesNotContain("第一次会话回答");
        RESPONSES.add(answer("另一个会话"));
        http.postForEntity("/api/examples/text/configured",
                Map.of("message", "新问题", "conversationId", "conversation-b", "memoryConversationId", "memory-b"),
                JsonNode.class);
        assertThat(REQUESTS.get(2).path("messages").toString()).doesNotContain("历史问题", "本次没有取得工具查询结果", "第一次会话回答", "追问");
    }

    @Test
    void configuredTextRejectsMissingConversationIdentityBeforeCallingModel() {
        var response = http.postForEntity("/api/examples/text/configured", Map.of("message", "问候"), JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(REQUESTS).isEmpty();
    }

    @Test
    void configuredTextRequiresAnExplicitMemoryIdentityBeforeCallingModel() {
        var response = http.postForEntity("/api/examples/text/configured",
                Map.of("message", "问候", "conversationId", "correlation-only"), JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().path("code").asString()).isEqualTo("INVALID_REQUEST");
        assertThat(REQUESTS).isEmpty();
    }

    @Test
    void modelClaimsWithoutToolAreBlockedAndTraceDoesNotLeakBetweenRequests() throws Exception {
        RESPONSES.add(toolCall("crm.customer.query", "C1001"));
        RESPONSES.add(answer("第一次查询完成"));
        assertThat(ask().path("evidenceStatus").asString()).isEqualTo("TOOL_RESULT_AVAILABLE");
        RESPONSES.add(answer("企业系统显示客户资产 100 万"));
        var result = ask();
        assertThat(result.path("evidenceStatus").asString()).isEqualTo("BLOCKED");
        assertThat(result.path("answer").asString()).doesNotContain("100 万");
        assertThat(result.has("evidence")).isFalse();
    }

    @Test
    void remoteFailureIsRecordedWithoutLeakingUpstreamBody(CapturedOutput output) throws Exception {
        RESPONSES.add(toolCall("legacy.customer.query", "missing"));
        var result = askFailed();
        assertPublicExecutionFailure(result);
        assertThat(result.toString()).doesNotContain("secret-database-password");
        assertThat(output.getOut()).doesNotContain("secret-database-password");
        assertThat(REMOTE_CALLS.get()).isEqualTo(1);
    }

    @Test
    void unknownLocalCustomerFailsTheRequestWithoutPublishingEvidence() throws Exception {
        RESPONSES.add(toolCall("crm.customer.query", "unknown"));
        var result = askFailed();
        assertPublicExecutionFailure(result);
    }

    @ParameterizedTest
    @ValueSource(strings = { "crm.customer.query", "legacy.customer.query" })
    void blankCustomerIdIsRejectedByBusinessToolBeforeRemoteCall(String tool) throws Exception {
        RESPONSES.add(toolCall(tool, ""));
        var result = askFailed();
        assertPublicExecutionFailure(result);
        assertThat(REMOTE_CALLS.get()).isZero();
    }

    private static void assertPublicExecutionFailure(JsonNode error) {
        assertThat(error.path("code").asString()).isEqualTo("EXECUTION_FAILED");
        assertThat(error.path("executionId").asString()).isNotBlank();
        assertThat(error.has("evidence")).isFalse();
    }

    @Test
    void streamingWithoutEvidenceDoesNotLeakAnyModelText() throws Exception {
        RESPONSES.add(answer("企业系统显示客户资产 100 万"));
        var result = http.postForEntity("/api/agent/stream", Map.of("message", "查询客户 C1001"), String.class);
        assertThat(result.getStatusCode().value()).isEqualTo(200);
        assertThat(result.getHeaders().getContentType().toString()).startsWith("text/event-stream");
        assertThat(result.getBody()).contains("event:start", "event:complete", "本次没有取得工具查询结果")
            .doesNotContain("event:delta", "100 万", "BLOCKED", "evidence");
    }

    @Test
    void streamingToolFailureDoesNotExposeEvidenceOrUpstreamError(CapturedOutput output) throws Exception {
        RESPONSES.add(toolCall("legacy.customer.query", "missing"));
        var result = http.postForEntity("/api/agent/stream", Map.of("message", "查询客户"), String.class);
        assertThat(result.getBody()).contains("event:error", "notice", "EXECUTION_FAILED")
            .doesNotContain("event:complete", "event:delta", "secret-database-password", "\"evidence\"", "\"status\"");
        assertThat(output.getOut()).doesNotContain("secret-database-password");
    }

    @Test
    void streamingFailureBeforeToolExecutionEndsWithErrorEvent() throws Exception {
        RESPONSES.add(toolCall("unregistered.tool", "C1001"));
        var result = http.postForEntity("/api/agent/stream", Map.of("message", "查询客户"), String.class);
        assertThat(result.getBody()).contains("event:start", "event:error")
            .doesNotContain("event:delta", "event:complete", "unregistered.tool");
        var events = result.getBody().lines().filter(line -> line.startsWith("data:")).map(line -> {
            try {
                return JSON.readTree(line.substring(5));
            }
            catch (Exception error) {
                throw new AssertionError(error);
            }
        }).toList();
        assertThat(events.getFirst().path("executionId").asString()).isNotBlank()
            .isEqualTo(events.getLast().path("executionId").asString());
    }

    @Test
    void streamingInvalidInputIsRejectedBeforeOpeningModelStream() {
        var result = http.postForEntity("/api/agent/stream", Map.of("message", "  "), String.class);
        assertThat(result.getStatusCode().value()).isEqualTo(400);
        assertThat(REQUESTS).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = { "crm.customer.query", "legacy.customer.query" })
    void streamingEmitsDeltaBeforeModelFinishesAndCompletesWithoutEvidence(String tool) throws Exception {
        RESPONSES.add(toolCall(tool, "C1001"));
        RESPONSES.add(JSON.writeValueAsString(
                Map.of("model", "qwen3:1.7b", "done", false, "message", Map.of("role", "assistant", "content", "客户")))
                + "\n" + answer("查询完成"));
        var gate = new CountDownLatch(1);
        STREAM_TAIL_GATE = gate;
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/agent/stream"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"message\":\"查询客户 C1001\"}"))
            .timeout(java.time.Duration.ofSeconds(15))
            .build();
        try (var client = HttpClient.newHttpClient();
                var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream()).body();
                var reader = new BufferedReader(new InputStreamReader(response, StandardCharsets.UTF_8))) {
            var body = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                body.append(line).append('\n');
                if (line.startsWith("data:") && body.toString().contains("event:delta")) {
                    assertThat(gate.getCount()).isEqualTo(1);
                    assertThat(body.toString()).contains("客户").doesNotContain("event:complete");
                    gate.countDown();
                    break;
                }
            }
            assertThat(gate.getCount()).isZero();
            while ((line = reader.readLine()) != null) {
                body.append(line).append('\n');
            }
            assertThat(body.toString()).contains("event:complete", "查询完成")
                .doesNotContain("evidence", "TOOL_RESULT_AVAILABLE", "C1001", "SUCCEEDED");
            assertThat(REQUESTS).hasSize(2);
        }
        finally {
            gate.countDown();
        }
    }

    private JsonNode ask() {
        var response = http.postForEntity("/api/agent", Map.of("message", "查询客户 C1001"), JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        return response.getBody();
    }

    private JsonNode askFailed() {
        var response = http.postForEntity("/api/agent", Map.of("message", "查询客户 C1001"), JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody().path("executionId").asString()).isNotBlank();
        return response.getBody();
    }

    private static String toolCall(String tool, Object id) throws Exception {
        return JSON.writeValueAsString(Map.of("model", "qwen3:1.7b", "done", true, "done_reason", "stop", "message",
                Map.of("role", "assistant", "content", "", "tool_calls",
                        List.of(Map.of("function", Map.of("name", tool, "arguments", Map.of("customerId", id)))))));
    }

    private static String answer(String text) throws Exception {
        return JSON.writeValueAsString(Map.of("model", "qwen3:1.7b", "done", true, "done_reason", "stop", "message",
                Map.of("role", "assistant", "content", text)));
    }

    private static HttpServer startProvider() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/chat", exchange -> {
                var request = JSON.readTree(exchange.getRequestBody());
                REQUESTS.add(request);
                String body = RESPONSES.poll();
                if (request.path("stream").asBoolean() && body != null) {
                    exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson");
                    exchange.sendResponseHeaders(200, 0);
                    try {
                        String[] lines = body.split("\n");
                        for (int index = 0; index < lines.length; index++) {
                            exchange.getResponseBody().write((lines[index] + "\n").getBytes(StandardCharsets.UTF_8));
                            exchange.getResponseBody().flush();
                            if (index == 0 && lines.length > 1 && STREAM_TAIL_GATE != null) {
                                if (!STREAM_TAIL_GATE.await(10, TimeUnit.SECONDS)) {
                                    throw new java.io.IOException("测试未在模型完成前收到 delta");
                                }
                            }
                        }
                    }
                    catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                    }
                    finally {
                        exchange.close();
                    }
                    return;
                }
                byte[] bytes = (body == null ? "{}" : body).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(body == null ? 500 : 200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.createContext("/customers/", exchange -> {
                REMOTE_CALLS.incrementAndGet();
                boolean exists = exchange.getRequestURI().getPath().equals("/customers/C1001");
                byte[] bytes = (exists ? "{\"customerId\":\"C1001\",\"source\":\"test-fixture\"}"
                        : "secret-database-password")
                    .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(exists ? 200 : 500, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
            return server;
        }
        catch (java.io.IOException error) {
            throw new IllegalStateException(error);
        }
    }

}
