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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate
@ActiveProfiles({ "tool-recovery", "short-limits" })
class DemoRecoveryAndLimitsTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Queue<String> RESPONSES = new ConcurrentLinkedQueue<>();

    private static final List<JsonNode> REQUESTS = new CopyOnWriteArrayList<>();

    private static final HttpServer PROVIDER = provider();

    @Autowired
    TestRestTemplate http;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry properties) {
        properties.add("spring.ai.ollama.base-url", () -> "http://127.0.0.1:" + PROVIDER.getAddress().getPort());
    }

    @BeforeEach
    void reset() {
        RESPONSES.clear();
        REQUESTS.clear();
    }

    @AfterAll
    static void stop() {
        PROVIDER.stop(0);
    }

    @Test
    void springAiRecoveryContinuesModelLoopAndPreservesFailedToolEvidence() throws Exception {
        RESPONSES.add(JSON.writeValueAsString(Map.of("model", "qwen3:1.7b", "done", true, "message",
                Map.of("role", "assistant", "content", "", "tool_calls", List.of(Map.of("function",
                        Map.of("name", "crm.customer.query", "arguments", Map.of("customerId", "unknown"))))))));
        RESPONSES.add(answer("工具查询失败，无法提供客户数据。"));
        var response = http.postForEntity("/api/examples/tools/callback", Map.of("message", "查询 unknown"),
                JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().path("executionId").asString()).isNotBlank();
        assertThat(response.getBody().path("value").path("result").path("output").path("text").asString())
            .contains("工具查询失败");
        assertThat(response.getBody().path("evidence").get(0).path("status").asString()).isEqualTo("FAILED");
        assertThat(REQUESTS).hasSize(2);
        assertThat(REQUESTS.getLast().path("messages").toString()).contains("tool");
    }

    @Test
    void configuredTextInputLimitRejectsBeforeCallingTheProvider() {
        var response = http.postForEntity("/api/agent", Map.of("message", "x".repeat(21)), JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(REQUESTS).isEmpty();
    }

    @Test
    void configuredTextOutputLimitFailsWithExecutionId() throws Exception {
        RESPONSES.add(answer("x".repeat(41)));
        var response = http.postForEntity("/api/agent", Map.of("message", "问候"), JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody().path("executionId").asString()).isNotBlank();
    }

    @Test
    void nativeExampleKeepsLongInputAndOutputUnderTheSameTextLimits() throws Exception {
        RESPONSES.add(answer("x".repeat(41)));
        var response = http.postForEntity("/api/examples/native/response", Map.of("message", "y".repeat(21)),
                JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().path("value").path("result").path("output").path("text").asString()).hasSize(41);
    }

    private String answer(String text) throws Exception {
        return JSON.writeValueAsString(
                Map.of("model", "qwen3:1.7b", "done", true, "message", Map.of("role", "assistant", "content", text)));
    }

    private static HttpServer provider() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/chat", exchange -> {
                REQUESTS.add(JSON.readTree(exchange.getRequestBody()));
                String response = RESPONSES.poll();
                byte[] body = (response == null ? "{}" : response).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(response == null ? 500 : 200, body.length);
                exchange.getResponseBody().write(body);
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
