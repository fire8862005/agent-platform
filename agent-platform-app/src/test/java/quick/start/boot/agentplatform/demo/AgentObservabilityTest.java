package quick.start.boot.agentplatform.demo;

import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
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
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.StrictEvidencePolicy;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class AgentObservabilityTest {

    private final ChatModel model = TestChatModels.create();

    private final ObservationRegistry observations = ObservationRegistry.create();

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private final List<Observation.Context> stopped = new CopyOnWriteArrayList<>();

    private AgentClient service(Flux<ChatResponse> responses, Duration timeout) {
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
        when(model.stream(any(Prompt.class))).thenReturn(responses);
        var properties = new AgentProperties(2000, 32000, "secret-system", Duration.ofMinutes(3), timeout, timeout);
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties, observations);
        return new AgentClientFactory(executor, properties).builder("test", ChatClient.builder(model))
            .toolResolver(ignored -> List.of())
            .evidencePolicy(new StrictEvidencePolicy())
            .build();
    }

    private static ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    @Test
    void syncExecutionLinksResultLogsAndMetricsWithoutLoggingContent(CapturedOutput output) {
        var agent = service(Flux.empty(), Duration.ofSeconds(5));
        when(model.call(any(Prompt.class))).thenReturn(response("secret-model-answer"));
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
        var agent = service(Flux.just(response("unverified-answer")), Duration.ofSeconds(5));
        var response = agent.answerStream(AgentRequest.builder("查询").build());
        assertThat(stopped).isEmpty();
        verifyNoInteractions(model);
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
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory
            .getLogger("quick.start.boot.agentplatform");
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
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
            assertThat(output.getOut()).contains("outcome=failed", "java.lang.IllegalStateException");
            assertThat(appender.list).isNotEmpty().allSatisfy(event -> {
                assertThat(event.getFormattedMessage()).doesNotContain("secret-downstream-body");
                assertThat(event.getThrowableProxy()).isNull();
            });
        }
        finally {
            logger.detachAppender(appender);
            appender.stop();
        }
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
