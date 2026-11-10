package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.core.*;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.publisher.Mono;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ToolResultPolicyTest {

    private final List<AgentExecutionEvent> events = new CopyOnWriteArrayList<>();

    private final ToolCallback tool = mock(ToolCallback.class);

    private AgentRequestExecutor executor(ToolResultPolicy policy) {
        when(tool.getToolDefinition()).thenReturn(ToolDefinition.builder().name("business.query").description("query").inputSchema("{}").build());
        var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(10), Duration.ofSeconds(5), Duration.ofSeconds(5));
        return new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties, ObservationRegistry.NOOP,
                events::add, AgentExecutionLimits.DEFAULT, policy);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void businessFailureIsRecordedWithoutChangingTheResultOrFailingTheExecution(boolean streaming) {
        String raw = "application-specific-result";
        when(tool.call("{}")).thenReturn(raw);
        var executor = executor((callback, value) -> {
            assertThat(callback).isSameAs(tool);
            assertThat(value).isSameAs(raw);
            return EvidenceRecord.Status.FAILED;
        });
        java.util.function.Function<AgentRequestContext, String> operation = execution -> {
            String result = execution.wrap(tool).call("{}");
            assertThat(execution.evidence()).singleElement()
                .satisfies(evidence -> assertThat(evidence.status()).isEqualTo(EvidenceRecord.Status.FAILED));
            return result;
        };
        String result = streaming
                ? executor.stream(execution -> Mono.fromCallable(() -> operation.apply(execution)).flux()).blockLast()
                : executor.call(operation);
        assertThat(result).isSameAs(raw);
        assertThat(events.stream()
            .filter(AgentExecutionEvent.ToolCompleted.class::isInstance)
            .map(AgentExecutionEvent.ToolCompleted.class::cast)).singleElement()
            .satisfies(event -> assertThat(event.status()).isEqualTo(EvidenceRecord.Status.FAILED));
        assertThat(events.getLast()).isInstanceOf(AgentExecutionEvent.Completed.class);
    }

    @Test
    void defaultPolicyDoesNotInterpretBusinessText() {
        when(tool.call("{}")).thenReturn("failed: application-specific-text");
        executor(ToolResultPolicy.DEFAULT).call(execution -> {
            String result = execution.wrap(tool).call("{}");
            assertThat(execution.evidence().getFirst().status()).isEqualTo(EvidenceRecord.Status.SUCCEEDED);
            return result;
        });
    }

    @Test
    void thrownToolErrorsCannotBeReclassifiedByThePolicy() {
        var policy = mock(ToolResultPolicy.class);
        var executor = executor(policy);
        when(tool.call("{}")).thenThrow(new IllegalArgumentException("private-tool-detail"));
        assertThatThrownBy(() -> executor.call(execution -> execution.wrap(tool).call("{}")))
            .isInstanceOf(AgentExecutionException.class)
            .satisfies(error -> {
                var failure = (AgentExecutionException) error;
                assertThat(failure.evidence()).singleElement()
                    .satisfies(evidence -> assertThat(evidence.status()).isEqualTo(EvidenceRecord.Status.FAILED));
            });
        verifyNoInteractions(policy);
    }

    @Test
    void policyFailureDoesNotRetryTheTool() {
        var executor = executor((callback, value) -> {
            throw new IllegalStateException("policy failed");
        });
        when(tool.call("{}")).thenReturn("side-effect-completed");
        assertThatThrownBy(() -> executor.call(execution -> execution.wrap(tool).call("{}")))
            .hasRootCauseMessage("policy failed");
        verify(tool, times(1)).call("{}");
        assertThat(events.stream()
            .filter(AgentExecutionEvent.ToolCompleted.class::isInstance)
            .map(AgentExecutionEvent.ToolCompleted.class::cast)).singleElement()
            .satisfies(event -> assertThat(event.status()).isEqualTo(EvidenceRecord.Status.FAILED));
    }

}
