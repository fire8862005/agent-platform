package quick.start.boot.agentplatform.mcp.client;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import static org.assertj.core.api.Assertions.*;

@ExtendWith(OutputCaptureExtension.class)
class McpPreparationLoggingTest {

    @Test
    void slowCredentialPhaseIsVisibleBeforeCompletionAndTimingsCorrelateWithAnswer(CapturedOutput output)
            throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var enteredAt = new java.util.concurrent.atomic.AtomicLong();
        try (var server = new McpAgentToolsTest.ProtocolServer();
                var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            var tools = new McpAgentTools(new McpClientProperties(Map.of("business", server.connection())),
                    (name, caller) -> {
                        enteredAt.set(System.nanoTime());
                        entered.countDown();
                        try {
                            if (!release.await(5, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("test release timed out");
                            }
                        }
                        catch (InterruptedException error) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(error);
                        }
                        return new McpAccessToken("private-token", Instant.now().plusSeconds(60));
                    });
            long totalStart = System.nanoTime();
            var future = worker.submit(
                    () -> McpAgentToolsTest.agent(tools).answer(McpAgentToolsTest.request(tools, "alice", "tenant-a")));
            long releasedAt;
            try {
                assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
                assertThat(output.getAll()).contains("agent.mcp.stage.start", "stage=CREDENTIAL");
                assertThat(output.getAll()
                    .lines()
                    .filter(line -> line.contains("agent.mcp.stage.end") && line.contains("stage=CREDENTIAL")))
                    .isEmpty();
            }
            finally {
                releasedAt = System.nanoTime();
                release.countDown();
            }
            var answer = future.get(5, TimeUnit.SECONDS);
            long totalElapsed = System.nanoTime() - totalStart;
            var credentialEnd = output.getAll()
                .lines()
                .filter(line -> line.contains("agent.mcp.stage.end") && line.contains("stage=CREDENTIAL "))
                .findFirst()
                .orElseThrow();
            assertThat(durationNs(credentialEnd)).isGreaterThanOrEqualTo(releasedAt - enteredAt.get());
            var createEnd = output.getAll()
                .lines()
                .filter(line -> line.contains("agent.mcp.stage.end") && line.contains("stage=CREATE "))
                .findFirst()
                .orElseThrow();
            assertThat(durationNs(createEnd)).isGreaterThanOrEqualTo(durationNs(credentialEnd));
            for (String stage : new String[] { "CREDENTIAL", "CREATE", "INITIALIZE", "DISCOVER" }) {
                assertThat(output.getAll()
                    .lines()
                    .filter(line -> line.contains("agent.mcp.stage.end") && line.contains("stage=" + stage + " ")))
                    .singleElement()
                    .satisfies(line -> assertThat(line)
                        .contains("executionId=" + answer.executionId(), "connection=business", "outcome=succeeded")
                        .containsPattern("durationMs=\\d+")
                        .containsPattern("durationNs=\\d+"))
                    .satisfies(line -> assertThat(durationNs(line)).isBetween(0L, totalElapsed));
            }
            assertThat(output.getAll()).contains("toolCount=1").doesNotContain("private-token", "tenant-a");
        }
    }

    @Test
    void credentialFailureRecordsNestedFailedTimingsAndPreservesCredentialStage(CapturedOutput output)
            throws Exception {
        try (var server = new McpAgentToolsTest.ProtocolServer()) {
            var tools = new McpAgentTools(new McpClientProperties(Map.of("business", server.connection())),
                    (name, caller) -> {
                        throw new IllegalStateException("private-credential-response");
                    });
            var error = catchThrowableOfType(
                    () -> McpAgentToolsTest.agent(tools).answer(McpAgentToolsTest.request(tools, "alice", "tenant-a")),
                    AgentExecutionException.class);
            for (String stage : new String[] { "CREDENTIAL", "CREATE" }) {
                assertThat(output.getAll()
                    .lines()
                    .filter(line -> line.contains("agent.mcp.stage.end") && line.contains("stage=" + stage + " ")))
                    .singleElement()
                    .satisfies(line -> assertThat(line).contains("executionId=" + error.executionId(), "outcome=failed",
                            "durationNs="));
            }
            assertThat(output.getAll()).contains("agent.mcp.connection.failed", "stage=CREDENTIAL")
                .doesNotContain("private-credential-response", "stage=INITIALIZE");
            assertThat(server.initialized).hasValue(0);
        }
    }

    private static long durationNs(String line) {
        var matcher = java.util.regex.Pattern.compile("durationNs=(\\d+)").matcher(line);
        assertThat(matcher.find()).isTrue();
        return Long.parseLong(matcher.group(1));
    }

    @Test
    void failedDiscoveryStillEmitsEndTimingWithoutSensitiveMessages(CapturedOutput output) throws Exception {
        try (var server = new McpAgentToolsTest.ProtocolServer()) {
            server.rejectMethod = "tools/list";
            var tools = McpAgentToolsTest.tools(server);
            var error = catchThrowableOfType(
                    () -> McpAgentToolsTest.agent(tools).answer(McpAgentToolsTest.request(tools, "alice", "tenant-a")),
                    AgentExecutionException.class);
            assertThat(output.getAll()
                .lines()
                .filter(line -> line.contains("agent.mcp.stage.end") && line.contains("stage=DISCOVER ")))
                .singleElement()
                .satisfies(line -> assertThat(line).contains("executionId=" + error.executionId(), "outcome=failed",
                        "durationMs="));
            server.awaitClosed(1);
        }
    }

}
