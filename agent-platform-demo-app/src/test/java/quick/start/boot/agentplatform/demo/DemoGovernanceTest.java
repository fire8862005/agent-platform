package quick.start.boot.agentplatform.demo;

import tools.jackson.databind.JsonNode;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** 治理示例使用真实 HTTP 交付，不依赖 Ollama 或远程样例在线。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate
@ActiveProfiles("short-timeouts")
class DemoGovernanceTest {

    @Autowired
    TestRestTemplate http;

    @Autowired
    MeterRegistry meters;

    @LocalServerPort
    int port;

    @Test
    void explicitBusinessBlockKeepsItsOwnResultAndIsObservedAsBlocked() {
        var response = http.getForEntity("/api/examples/governance/blocked", JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().path("executionId").asString()).isNotBlank();
        assertThat(response.getBody().path("value").asString()).isEqualTo("演示业务规则拦截");
        assertThat(meters.get("agent.execution").tag("outcome", "blocked").timer().count()).isPositive();
    }

    @Test
    void failureAfterToolCompletionDoesNotExposeEvidenceInHttpError() {
        var response = http.getForEntity("/api/examples/governance/failure", JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody().path("executionId").asString()).isNotBlank();
        assertThat(response.getBody().path("code").asString()).isEqualTo("EXECUTION_FAILED");
        assertThat(response.getBody().has("evidence")).isFalse();
        assertThat(response.getBody().toString()).doesNotContain("演示工具成功后的后续失败");
    }

    @Test
    void synchronousDelayUsesConfiguredTotalTimeout() {
        var response = http.getForEntity("/api/examples/governance/delay", JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody().path("executionId").asString()).isNotBlank();
        assertThat(meters.get("agent.execution").tag("mode", "sync").tag("outcome", "timed_out").timer().count())
            .isPositive();
    }

    @Test
    void idleAndContinuousStreamsEndWithErrorsForTheirRespectiveTimeouts() {
        for (String path : new String[] { "idle", "ticks" }) {
            var response = http.getForEntity("/api/examples/governance/" + path, String.class);
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getBody()).contains("event:tick", "event:error", "executionId")
                .doesNotContain("event:complete", "\"evidence\"");
        }
        assertThat(meters.get("agent.execution").tag("mode", "stream").tag("outcome", "timed_out").timer().count())
            .isGreaterThanOrEqualTo(2);
    }

    @Test
    void closingStreamingHttpResponseCancelsTheEnhancedOperation() throws Exception {
        long before = cancelledCount();
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/examples/governance/ticks"))
            .timeout(Duration.ofSeconds(5))
            .GET()
            .build();
        try (var client = HttpClient.newHttpClient();
                var body = client.send(request, HttpResponse.BodyHandlers.ofInputStream()).body();
                var reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null && !line.startsWith("data:")) {
            }
            assertThat(line).isNotNull().contains("executionId");
        }
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> assertThat(cancelledCount()).isGreaterThan(before));
    }

    private long cancelledCount() {
        var timer = meters.find("agent.execution").tag("mode", "stream").tag("outcome", "cancelled").timer();
        return timer == null ? 0 : timer.count();
    }

}
