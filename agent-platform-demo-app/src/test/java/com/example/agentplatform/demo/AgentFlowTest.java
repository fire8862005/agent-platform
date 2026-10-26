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

    private JsonNode ask() {
        var response = http.postForEntity("/api/agent", Map.of("message", "查询客户 C1001"), JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        return response.getBody();
    }

    private static String toolCall(String tool, String id) throws Exception {
        return JSON.writeValueAsString(Map.of("model", "qwen3:1.7b", "done", true, "message",
                Map.of("role", "assistant", "content", "", "tool_calls",
                        List.of(Map.of("function", Map.of("name", tool, "arguments", Map.of("customerId", id)))))));
    }

    private static String answer(String text) throws Exception {
        return JSON.writeValueAsString(
                Map.of("model", "qwen3:1.7b", "done", true, "message", Map.of("role", "assistant", "content", text)));
    }

    private static HttpServer startProvider() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/chat", exchange -> {
                REQUESTS.add(JSON.readTree(exchange.getRequestBody()));
                String body = RESPONSES.poll();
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
