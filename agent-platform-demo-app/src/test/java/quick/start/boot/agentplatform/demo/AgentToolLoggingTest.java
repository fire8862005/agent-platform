package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.EvidenceTrace;
import quick.start.boot.agentplatform.core.ToolEvidence;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentToolRequest;
import quick.start.boot.agentplatform.springai.AgentToolResolver;
import quick.start.boot.agentplatform.springai.EvidenceToolCallback;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class AgentToolLoggingTest {

    private static final String INPUT = "{\"credential\":\"secret-argument\"}";

    private static final String RESULT = "{\"value\":\"secret-result\"}";

    @Test
    void selectionLogsChosenNamesAndEmptySetsWithoutLoggingBusinessContext(CapturedOutput output) {
        var callback = tool();
        var executor = executor(request -> request.context().isEmpty() ? List.of() : List.of(callback));
        for (var context : List.<Map<String, Object>>of(Map.of("tenant", "secret-tenant"), Map.of())) {
            String id = executor.call(execution -> {
                execution.selectTools(new AgentToolRequest("secret-question", context));
                return execution.executionId();
            });
            assertThat(events(output, "agent.tools.select.start", id)).hasSize(1);
            assertThat(events(output, "agent.tools.select.end", id)).singleElement().satisfies(line -> {
                assertThat(line).contains("status=SUCCEEDED", "durationMs=", "toolCount=" + (context.isEmpty() ? 0 : 1),
                        "tools=" + (context.isEmpty() ? "[]" : "[orders.query]"));
            });
            assertThat(events(output, "agent.tool.start", id)).isEmpty();
        }
        assertThat(output.getAll()).doesNotContain("secret-question", "secret-tenant");
    }

    @Test
    void resolverAndValidationFailuresLogFailedSelectionWithoutExceptionMessages(CapturedOutput output) {
        var callback = tool();
        List<AgentToolResolver> resolvers = List.of(request -> {
            throw new IllegalStateException("secret-resolver-error");
        }, request -> List.of(callback, callback));
        for (var resolver : resolvers) {
            assertThatThrownBy(() -> executor(resolver)
                .call(execution -> execution.selectTools(new AgentToolRequest("secret-question", Map.of()))))
                .isInstanceOfSatisfying(AgentExecutionException.class, failure -> {
                    String id = failure.executionId();
                    assertThat(events(output, "agent.tools.select.start", id)).hasSize(1);
                    assertThat(events(output, "agent.tools.select.end", id)).singleElement().satisfies(line -> {
                        assertThat(line).contains("status=FAILED", "durationMs=",
                                "errorType=" + failure.getCause().getClass().getName());
                    });
                    assertThat(events(output, "agent.tool.start", id)).isEmpty();
                });
        }
        assertThat(output.getAll()).doesNotContain("secret-resolver-error", "secret-question");
    }

    @Test
    void repeatedAndConcurrentCallsHavePairedIdsAndStartLogsBeforeCompletion(CapturedOutput output) throws Exception {
        var callback = tool();
        var trace = new EvidenceTrace();
        String id = UUID.randomUUID().toString();
        var wrapped = new EvidenceToolCallback(callback, trace, new ObjectMapper(), id);
        assertThat(wrapped.call(INPUT)).isEqualTo(RESULT);
        assertThat(wrapped.call(INPUT)).isEqualTo(RESULT);

        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var context = new ToolContext(Map.of("credential", "secret-context"));
        when(callback.call(INPUT, context)).thenAnswer(invocation -> {
            entered.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return RESULT;
        });
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> wrapped.call(INPUT, context));
            var second = pool.submit(() -> wrapped.call(INPUT, context));
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(events(output, "agent.tool.start", id)).hasSize(4);
                assertThat(events(output, "agent.tool.end", id)).hasSize(2);
            }
            finally {
                release.countDown();
            }
            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo(RESULT);
            assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo(RESULT);
        }

        var starts = events(output, "agent.tool.start", id);
        var ends = events(output, "agent.tool.end", id);
        var startIds = starts.stream().map(this::toolCallId).toList();
        assertThat(startIds).hasSize(4).doesNotHaveDuplicates();
        assertThat(ends.stream().map(this::toolCallId).toList()).containsExactlyInAnyOrderElementsOf(startIds);
        for (String start : starts) {
            String end = ends.stream()
                .filter(line -> toolCallId(line).equals(toolCallId(start)))
                .findFirst()
                .orElseThrow();
            assertThat(output.getAll().indexOf(start)).isLessThan(output.getAll().indexOf(end));
            assertThat(end).contains("tool=orders.query", "status=SUCCEEDED", "durationMs=");
        }
        assertThat(trace.snapshot()).hasSize(4);
        verify(callback, times(2)).call(eq(INPUT), same(context));
        assertThat(output.getAll()).doesNotContain("secret-argument", "secret-result", "secret-context");
    }

    @Test
    void failuresRetainOriginalThrowableAndLogOnlyTypes(CapturedOutput output) {
        List<Throwable> failures = List.of(
                new IllegalStateException("secret-tool-error", new IllegalArgumentException("secret-root-error")),
                new AssertionError("secret-fatal-error", new UnsupportedOperationException("secret-root-error")));
        for (var failure : failures) {
            var callback = tool();
            when(callback.call(INPUT)).thenThrow(failure);
            var trace = new EvidenceTrace();
            String id = UUID.randomUUID().toString();
            var wrapped = new EvidenceToolCallback(callback, trace, new ObjectMapper(), id);

            assertThatThrownBy(() -> wrapped.call(INPUT)).isSameAs(failure);
            var starts = events(output, "agent.tool.start", id);
            assertThat(starts).hasSize(1);
            assertThat(events(output, "agent.tool.end", id)).singleElement().satisfies(line -> {
                assertThat(line).contains("toolCallId=" + toolCallId(starts.getFirst()), "status=FAILED", "durationMs=",
                        "errorType=" + failure.getClass().getName(),
                        "causeType=" + failure.getCause().getClass().getName());
            });
            assertThat(trace.toolEvidence()).singleElement().satisfies(evidence -> {
                assertThat(evidence.status()).isEqualTo(EvidenceRecord.Status.FAILED);
                assertThat(evidence.result().toString()).doesNotContain("secret-");
            });
        }
        assertThat(output.getAll()).doesNotContain("secret-tool-error", "secret-fatal-error", "secret-root-error",
                "secret-argument", "secret-result");
    }

    @Test
    void recoveredToolFailureIsLoggedEvenWhenExecutionCompletesNormally(CapturedOutput output) {
        var callback = tool();
        var failure = new IllegalStateException("secret-recovered-error");
        when(callback.call(INPUT)).thenThrow(failure);
        String id = executor(request -> List.of()).call(execution -> {
            assertThatThrownBy(() -> execution.wrap(callback).call(INPUT)).isSameAs(failure);
            return execution.executionId();
        });
        assertThat(events(output, "agent.tool.end", id)).singleElement()
            .satisfies(line -> assertThat(line).contains("status=FAILED", "errorType=java.lang.IllegalStateException"));
        assertThat(events(output, "agent.execution.end", id)).singleElement()
            .satisfies(line -> assertThat(line).contains("outcome=succeeded", "toolCount=1"));
        assertThat(output.getAll()).doesNotContain("secret-recovered-error");
    }

    @Test
    void streamingSubscriptionsCorrelateSelectionAndToolLogsWithIndependentExecutionIds(CapturedOutput output) {
        var callback = tool();
        var executor = executor(request -> List.of(callback));
        var stream = executor.stream(execution -> Flux.defer(() -> {
            var selected = execution.selectTools(new AgentToolRequest("secret-question", Map.of()));
            assertThat(selected[0].call(INPUT)).isEqualTo(RESULT);
            return Flux.just(execution.executionId());
        }));
        String first = stream.blockLast(Duration.ofSeconds(5));
        String second = stream.blockLast(Duration.ofSeconds(5));
        assertThat(first).isNotEqualTo(second);
        for (String id : List.of(first, second)) {
            assertThat(events(output, "agent.tools.select.end", id)).hasSize(1);
            var starts = events(output, "agent.tool.start", id);
            assertThat(starts).hasSize(1);
            assertThat(events(output, "agent.tool.end", id)).singleElement()
                .satisfies(line -> assertThat(line).contains("toolCallId=" + toolCallId(starts.getFirst())));
        }
        assertThat(output.getAll()).doesNotContain("secret-question", "secret-argument", "secret-result");
    }

    private AgentRequestExecutor executor(AgentToolResolver resolver) {
        return new AgentRequestExecutor(resolver, new ObjectMapper(), new AgentProperties(2000, 32000, "",
                Duration.ofMinutes(3), Duration.ofSeconds(5), Duration.ofSeconds(5)), ObservationRegistry.NOOP);
    }

    private ToolCallback tool() {
        var callback = mock(ToolCallback.class);
        when(callback.getToolDefinition()).thenReturn(ToolDefinition.builder()
            .name("orders.query")
            .description("secret-description")
            .inputSchema("{}")
            .build());
        when(callback.call(anyString())).thenReturn(RESULT);
        return callback;
    }

    private List<String> events(CapturedOutput output, String event, String executionId) {
        return output.getAll()
            .lines()
            .filter(line -> line.contains(event + " ") && line.contains("executionId=" + executionId))
            .toList();
    }

    private String toolCallId(String line) {
        var matcher = Pattern.compile("\\btoolCallId=([^\\s]+)").matcher(line);
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }

}
