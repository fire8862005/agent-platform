package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.StrictEvidencePolicy;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class AgentObservabilityTest {

    private final ChatClient client = mock(ChatClient.class);

    private final ChatClient.ChatClientRequestSpec request = mock(ChatClient.ChatClientRequestSpec.class, RETURNS_SELF);

    private final ChatClient.StreamResponseSpec stream = mock(ChatClient.StreamResponseSpec.class);

    private final ChatClient.CallResponseSpec call = mock(ChatClient.CallResponseSpec.class);

    private final ObservationRegistry observations = ObservationRegistry.create();

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private final List<Observation.Context> stopped = new CopyOnWriteArrayList<>();

    private AgentClient service(Flux<String> content, Duration timeout) {
        observations.observationConfig()
            .observationHandler(new DefaultMeterObservationHandler(meters))
            .observationHandler(new ObservationHandler<Observation.Context>() {
                @Override
                public boolean supportsContext(Observation.Context context) {
                    return true;
                }

                @Override
                public void onStop(Observation.Context context) {
                    stopped.add(context);
                }
            });
        when(client.prompt()).thenReturn(request);
        when(request.stream()).thenReturn(stream);
        when(stream.content()).thenReturn(content);
        when(request.call()).thenReturn(call);
        var properties = new AgentProperties(2000, 32000, "secret-system", Duration.ofMinutes(3), timeout, timeout);
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties, observations);
        return new AgentClientFactory(executor, properties).create(AgentDefinition.builder("test", client)
            .toolResolver(ignored -> List.of())
            .evidencePolicy(new StrictEvidencePolicy())
            .build());
    }

    @Test
    void syncExecutionLinksResultLogsAndMetricsWithoutLoggingContent(CapturedOutput output) {
        var agent = service(Flux.empty(), Duration.ofSeconds(5));
        when(call.content()).thenReturn("secret-model-answer");
        var parent = Observation.start("test.http", observations);
        AgentClient.Answer result;
        try (var scope = parent.openScope()) {
            result = agent.answer(
                    AgentRequest.builder("secret-question").toolContext(Map.of("credential", "secret-token")).build());
        }
        finally {
            parent.stop();
        }
        assertThat(result.executionId()).isNotBlank();
        assertThat(stopped.stream().filter(ctx -> ctx.getName().equals("agent.execution")).toList()).singleElement()
            .satisfies(ctx -> {
                assertThat(ctx.getParentObservation()).isSameAs(parent);
                assertThat(ctx.getHighCardinalityKeyValue("execution.id").getValue()).isEqualTo(result.executionId());
            });
        assertThat(meters.get("agent.execution").tag("outcome", "blocked").timer().count()).isEqualTo(1);
        assertThat(meters.get("agent.execution").timer().getId().getTags())
            .noneMatch(tag -> tag.getKey().equals("execution.id"));
        assertThat(output.getOut()).contains(result.executionId(), "outcome=blocked")
            .doesNotContain("secret-question", "secret-token", "secret-model-answer", "secret-system");
    }

    @Test
    void streamingIsLazyAndEachSubscriptionHasOneIndependentTerminalRecord() {
        var agent = service(Flux.just("unverified-answer"), Duration.ofSeconds(5));
        var response = agent.answerStream(AgentRequest.builder("查询").build());
        assertThat(stopped).isEmpty();
        verifyNoInteractions(client);
        var first = response.collectList().block(Duration.ofSeconds(5));
        var second = response.collectList().block(Duration.ofSeconds(5));
        assertThat(first.getFirst().executionId()).isEqualTo(first.getLast().executionId());
        assertThat(second.getFirst().executionId()).isEqualTo(second.getLast().executionId());
        assertThat(first.getFirst().executionId()).isNotEqualTo(second.getFirst().executionId());
        assertThat(stopped).hasSize(2);
        assertThat(meters.get("agent.execution").tag("mode", "stream").tag("outcome", "blocked").timer().count())
            .isEqualTo(2);
    }

    @Test
    void streamingFailureIsRecordedOnceAndCarriesTheStartedExecutionId(CapturedOutput output) {
        var agent = service(Flux.error(new IllegalStateException("secret-downstream-body")), Duration.ofSeconds(5));
        var id = new java.util.concurrent.atomic.AtomicReference<String>();
        StepVerifier.create(agent.answerStream(AgentRequest.builder("查询").build()))
            .assertNext(chunk -> id.set(chunk.executionId()))
            .expectErrorSatisfies(error -> {
                assertThat(error).isInstanceOf(AgentExecutionException.class);
                assertThat(((AgentExecutionException) error).executionId()).isEqualTo(id.get());
            })
            .verify(Duration.ofSeconds(5));
        assertThat(stopped).hasSize(1);
        assertThat(meters.get("agent.execution").tag("outcome", "failed").timer().count()).isEqualTo(1);
        assertThat(meters.get("agent.execution").tag("outcome", "failed").timer().getId().getTag("error"))
            .isNotEqualTo("none")
            .isNotNull();
        assertThat(stopped.getFirst().getError()).isNotNull()
            .hasMessage("java.lang.IllegalStateException")
            .hasNoCause();
        assertThat(stopped.getFirst().getError().getStackTrace()).isEmpty();
        assertThat(output.getOut()).contains("outcome=failed", "java.lang.IllegalStateException")
            .doesNotContain("secret-downstream-body");
    }

    @Test
    void timeoutEndsObservationOnceAndDoesNotBecomeSuccessfulCompletion() {
        var agent = service(Flux.never(), Duration.ofMillis(50));
        StepVerifier.create(agent.answerStream(AgentRequest.builder("查询").build()))
            .expectNextCount(1)
            .expectErrorSatisfies(
                    error -> assertThat(error).hasCauseInstanceOf(java.util.concurrent.TimeoutException.class))
            .verify(Duration.ofSeconds(5));
        assertThat(stopped).hasSize(1);
        assertThat(meters.get("agent.execution").tag("outcome", "timed_out").timer().count()).isEqualTo(1);
        assertThat(stopped.getFirst().getError()).isNotNull()
            .hasMessage("java.util.concurrent.TimeoutException")
            .hasNoCause();
    }

    @Test
    void cancellationStopsObservationWithoutFailedOrCompletedResult() {
        var agent = service(Flux.never(), Duration.ofSeconds(30));
        StepVerifier.create(agent.answerStream(AgentRequest.builder("查询").build()))
            .expectNextCount(1)
            .thenAwait(Duration.ofMillis(50))
            .thenCancel()
            .verify(Duration.ofSeconds(5));
        assertThat(stopped).hasSize(1);
        assertThat(meters.get("agent.execution").tag("outcome", "cancelled").timer().count()).isEqualTo(1);
        assertThat(stopped.getFirst().getError()).isNull();
    }

}
