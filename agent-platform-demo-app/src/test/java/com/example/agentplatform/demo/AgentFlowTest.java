package com.example.agentplatform.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.assertj.core.api.Assertions.assertThat;

/** 用确定性的 Ollama 协议替身验证真实 Spring AI 自动工具循环，不依赖模型随机决策。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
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
    void actualToolLoopPublishesEvidenceAndReturnsResultToModel(String tool) throws Exception {
        RESPONSES.add(toolCall(tool, "C1001"));
        RESPONSES.add(answer("客户查询完成"));
        var result = ask();
        assertThat(result.path("evidenceStatus").asText()).isEqualTo("TOOL_RESULT_AVAILABLE");
        assertThat(result.path("notice").asText()).contains("尚未逐项校验");
        assertThat(result.path("tools").size()).isEqualTo(1);
        assertThat(result.path("tools").get(0).path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(result.path("tools").get(0).path("result").path("customerId").asText()).isEqualTo("C1001");
        assertThat(REQUESTS).hasSize(2);
        assertThat(REQUESTS.get(0).path("tools").toString()).contains("crm.customer.query", "legacy.customer.query");
        assertThat(REQUESTS.get(1).path("messages").toString()).contains("tool", "C1001");
        assertThat(REMOTE_CALLS.get()).isEqualTo(tool.startsWith("legacy") ? 1 : 0);
    }

    @Test
    void modelClaimsWithoutToolAreBlockedAndTraceDoesNotLeakBetweenRequests() throws Exception {
        RESPONSES.add(toolCall("crm.customer.query", "C1001"));
        RESPONSES.add(answer("第一次查询完成"));
        assertThat(ask().path("tools").size()).isEqualTo(1);
        RESPONSES.add(answer("企业系统显示客户资产 100 万"));
        var result = ask();
        assertThat(result.path("evidenceStatus").asText()).isEqualTo("BLOCKED");
        assertThat(result.path("answer").asText()).doesNotContain("100 万");
        assertThat(result.path("tools").size()).isZero();
    }

    @Test
    void remoteFailureIsRecordedWithoutLeakingUpstreamBody() throws Exception {
        RESPONSES.add(toolCall("legacy.customer.query", "missing"));
        var result = ask();
        assertThat(result.path("evidenceStatus").asText()).isEqualTo("BLOCKED");
        assertThat(result.path("tools").get(0).path("status").asText()).isEqualTo("FAILED");
        assertThat(result.toString()).doesNotContain("secret-database-password");
        assertThat(REMOTE_CALLS.get()).isEqualTo(1);
    }

    @Test
    void unknownLocalCustomerCannotProduceSuccessfulEvidence() throws Exception {
        RESPONSES.add(toolCall("crm.customer.query", "unknown"));
        var result = ask();
        assertThat(result.path("evidenceStatus").asText()).isEqualTo("BLOCKED");
        assertThat(result.path("tools").get(0).path("status").asText()).isEqualTo("BLOCKED");
    }

    @ParameterizedTest
    @ValueSource(strings = { "crm.customer.query", "legacy.customer.query" })
    void argumentTypeMismatchIsBlockedBeforeBusinessCall(String tool) throws Exception {
        RESPONSES.add(toolCall(tool, 1001));
        var result = ask();
        assertThat(result.path("evidenceStatus").asText()).isEqualTo("BLOCKED");
        assertThat(result.path("tools").get(0).path("status").asText()).isEqualTo("BLOCKED");
        assertThat(result.path("tools").get(0).path("result").path("error").asText()).contains("customerId", "String");
        assertThat(REMOTE_CALLS.get()).isZero();
    }

    @Test
    void streamingWithoutEvidenceDoesNotLeakAnyModelText() throws Exception {
        RESPONSES.add(answer("企业系统显示客户资产 100 万"));
        var result = http.postForEntity("/api/agent/stream", Map.of("message", "查询客户 C1001"), String.class);
        assertThat(result.getStatusCode().value()).isEqualTo(200);
        assertThat(result.getHeaders().getContentType().toString()).startsWith("text/event-stream");
        assertThat(result.getBody()).contains("event:start", "event:complete", "BLOCKED")
            .doesNotContain("event:delta", "100 万");
    }

    @Test
    void streamingToolFailureRetainsEvidenceAndDoesNotExposeUpstreamError() throws Exception {
        RESPONSES.add(toolCall("legacy.customer.query", "missing"));
        var result = http.postForEntity("/api/agent/stream", Map.of("message", "查询客户"), String.class);
        assertThat(result.getBody()).contains("event:complete", "BLOCKED", "FAILED")
            .doesNotContain("event:delta", "secret-database-password");
    }

    @Test
    void streamingFailureBeforeToolExecutionEndsWithErrorEvent() throws Exception {
        RESPONSES.add(toolCall("unregistered.tool", "C1001"));
        var result = http.postForEntity("/api/agent/stream", Map.of("message", "查询客户"), String.class);
        assertThat(result.getBody()).contains("event:start", "event:error")
            .doesNotContain("event:delta", "event:complete", "unregistered.tool");
    }

    @Test
    void streamingInvalidInputIsRejectedBeforeOpeningModelStream() {
        var result = http.postForEntity("/api/agent/stream", Map.of("message", "  "), String.class);
        assertThat(result.getStatusCode().value()).isEqualTo(400);
        assertThat(REQUESTS).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = { "crm.customer.query", "legacy.customer.query" })
    void streamingEmitsDeltaBeforeModelFinishesAndCompletesWithEvidence(String tool) throws Exception {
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
            assertThat(body.toString()).contains("event:complete", "TOOL_RESULT_AVAILABLE", "C1001", "SUCCEEDED");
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
