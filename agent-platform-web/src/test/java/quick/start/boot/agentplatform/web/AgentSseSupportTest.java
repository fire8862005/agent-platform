package quick.start.boot.agentplatform.web;

import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.ToolEvidence;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AgentContentFormat;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import quick.start.boot.agentplatform.web.config.AgentSseProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import static org.assertj.core.api.Assertions.assertThat;

class AgentSseSupportTest {

    private final AgentSseSupport sse = new AgentSseSupport(new AgentSseProperties(Duration.ofSeconds(1)));

    @Test
    void projectsOnlyTheCompleteResultAndSanitizesProjectionErrors() {
        var start = new AgentStreamEvent.Start("run");
        var complete = new AgentStreamEvent.Complete(answer("run"));
        var events = sse.adaptAnswer(Flux.just(start, complete), AgentClient.Answer::answer).collectList().block();
        assertThat(events).extracting(ServerSentEvent::event).containsExactly("start", "complete");
        assertThat(events.getLast().data()).isEqualTo("最终回答");
        var error = sse.adaptAnswer(Flux.just(complete), value -> {
            throw new IllegalStateException("secret");
        }).blockLast();
        assertThat(error.event()).isEqualTo("error");
        assertThat(error.data().toString()).contains("run").doesNotContain("secret");
    }

    @Test
    void mapsExplicitEventTypesInOrderWithExactlyOneLazyUpstreamSubscription() {
        var subscriptions = new AtomicInteger();
        var answer = answer("execution-a");
        var source = Flux.defer(() -> {
            subscriptions.incrementAndGet();
            return Flux.just(new AgentStreamEvent.Start("execution-a"),
                    new AgentStreamEvent.Delta("execution-a", "片段", AgentContentFormat.PLAIN_TEXT),
                    new AgentStreamEvent.Complete(answer));
        });
        var response = sse.adapt(source);
        assertThat(subscriptions).hasValue(0);
        StepVerifier.create(response).assertNext(event -> {
            assertThat(event.event()).isEqualTo("start");
            assertThat(event.data().executionId()).isEqualTo("execution-a");
        }).assertNext(event -> {
            assertThat(event.event()).isEqualTo("delta");
            assertThat(event.data().text()).isEqualTo("片段");
            assertThat(event.data().format()).isEqualTo(AgentContentFormat.PLAIN_TEXT);
        }).assertNext(event -> {
            assertThat(event.event()).isEqualTo("complete");
            assertThat(event.data().result().answer()).isEqualTo(answer.answer());
            assertThat(event.data().result().executionId()).isEqualTo(answer.executionId());
            assertThat(event.data().toString()).doesNotContain("private-tool-output", "evidence");
        }).verifyComplete();
        assertThat(subscriptions).hasValue(1);
    }

    @Test
    void failureProducesOneErrorEventWithEvidenceAndNoSyntheticCompletion() {
        var evidence = new ToolEvidence("query", ToolEvidence.CALLBACK_SOURCE, Map.of(), Map.of("error", "工具执行失败"),
                EvidenceRecord.Status.FAILED, Instant.now(), 1);
        var failure = new AgentExecutionException("execution-a", List.of(evidence),
                new IllegalStateException("secret-downstream-body"));
        var source = Flux.<AgentStreamEvent>just(new AgentStreamEvent.Start("execution-a"))
            .concatWith(Flux.error(failure));
        StepVerifier.create(sse.adapt(source)).expectNextCount(1).assertNext(event -> {
            assertThat(event.event()).isEqualTo("error");
            assertThat(event.data().executionId()).isEqualTo("execution-a");
            assertThat(failure.evidence()).containsExactly(evidence);
            assertThat(event.data().toString()).doesNotContain("evidence", "工具执行失败");
            assertThat(event.data().notice()).doesNotContain("secret-downstream-body", "IllegalStateException");
            assertThat(event.data().result()).isNull();
        }).verifyComplete();
    }

    @Test
    void mapsInteractionAsASeparateActionRequestWithSafePromptFields() {
        var interaction = new AgentStreamEvent.InteractionRequested("execution-a", "input-1", "CLARIFICATION",
                "请确认出发日期。", AgentContentFormat.PLAIN_TEXT);
        StepVerifier.create(sse.adapt(Flux.just(interaction))).assertNext(event -> {
            assertThat(event.event()).isEqualTo("interaction");
            assertThat(event.data().text()).isNull();
            assertThat(event.data().interaction().id()).isEqualTo("input-1");
            assertThat(event.data().interaction().kind()).isEqualTo("CLARIFICATION");
            assertThat(event.data().interaction().prompt()).isEqualTo("请确认出发日期。");
            assertThat(event.data().format()).isEqualTo(AgentContentFormat.PLAIN_TEXT);
        }).verifyComplete();
    }

    @Test
    void eachSubscriptionHasItsOwnExecutionIdFallbackAndDoesNotReusePreviousIds() {
        var attempts = new AtomicInteger();
        var source = Flux.<AgentStreamEvent>defer(() -> {
            int attempt = attempts.incrementAndGet();
            var failure = Flux.<AgentStreamEvent>error(new IllegalStateException("private-error"));
            return attempt == 1 ? Flux.<AgentStreamEvent>just(new AgentStreamEvent.Start("first")).concatWith(failure)
                    : failure;
        });
        var response = sse.adapt(source);
        StepVerifier.create(response)
            .expectNextCount(1)
            .assertNext(event -> assertThat(event.data().executionId()).isEqualTo("first"))
            .verifyComplete();
        StepVerifier.create(response).assertNext(event -> {
            assertThat(event.event()).isEqualTo("error");
            assertThat(event.data().executionId()).isNull();
        }).verifyComplete();
        assertThat(attempts).hasValue(2);
    }

    @Test
    void heartbeatsStopWhenTheSourceCompletes() {
        StepVerifier
            .withVirtualTime(() -> sse.adapt(Flux.<AgentStreamEvent>just(new AgentStreamEvent.Start("a"))
                .concatWith(Mono.delay(Duration.ofMillis(2500))
                    .map(ignored -> new AgentStreamEvent.Complete(answer("a"))))))
            .expectNextMatches(event -> "start".equals(event.event()))
            .thenAwait(Duration.ofSeconds(1))
            .expectNextMatches(event -> "keep-alive".equals(event.comment()) && event.data() == null)
            .thenAwait(Duration.ofSeconds(1))
            .expectNextMatches(event -> "keep-alive".equals(event.comment()))
            .thenAwait(Duration.ofMillis(500))
            .expectNextMatches(event -> "complete".equals(event.event()))
            .verifyComplete();
    }

    @Test
    void heartbeatsCannotRefreshTheUpstreamIdleTimeoutAndStopAfterFailure() {
        var cancelled = new AtomicInteger();
        StepVerifier
            .withVirtualTime(() -> sse.adapt(Flux.<AgentStreamEvent>just(new AgentStreamEvent.Start("a"))
                .concatWith(Flux.<AgentStreamEvent>never().doOnCancel(cancelled::incrementAndGet))
                .timeout(Duration.ofMillis(2500))).collectList())
            .thenAwait(Duration.ofSeconds(3))
            .assertNext(events -> {
                assertThat(events).extracting(ServerSentEvent::event).containsExactly("start", null, null, "error");
                assertThat(events.getLast().data().executionId()).isEqualTo("a");
                assertThat(events.getLast().data().notice()).doesNotContain("TimeoutException");
            })
            .verifyComplete();
        assertThat(cancelled).hasValue(1);
    }

    @Test
    void cancellationStopsHeartbeatAndCancelsUpstreamOnceWithoutGeneratingAnErrorEvent() {
        var subscriptions = new AtomicInteger();
        var cancellations = new AtomicInteger();
        StepVerifier
            .withVirtualTime(() -> sse.adapt(Flux.<AgentStreamEvent>never()
                .doOnSubscribe(ignored -> subscriptions.incrementAndGet())
                .doOnCancel(cancellations::incrementAndGet)))
            .thenAwait(Duration.ofSeconds(1))
            .expectNextMatches(event -> "keep-alive".equals(event.comment()))
            .thenCancel()
            .verify();
        assertThat(subscriptions).hasValue(1);
        assertThat(cancellations).hasValue(1);
    }

    @Test
    void zeroIntervalDisablesHeartbeatWhileKeepingTheOriginalCompletion() {
        var disabled = new AgentSseSupport(new AgentSseProperties(Duration.ZERO));
        StepVerifier.withVirtualTime(() -> disabled
            .adapt(Mono.delay(Duration.ofSeconds(3)).map(ignored -> new AgentStreamEvent.Complete(answer("a"))).flux()))
            .expectSubscription()
            .expectNoEvent(Duration.ofMillis(2999))
            .thenAwait(Duration.ofMillis(1))
            .expectNextMatches(event -> "complete".equals(event.event()))
            .verifyComplete();
    }

    @Test
    void slowConsumersDropExcessHeartbeatsWithoutFailingOrResubscribing() {
        var subscriptions = new AtomicInteger();
        StepVerifier
            .withVirtualTime(
                    () -> sse.adapt(
                            Flux.<AgentStreamEvent>never().doOnSubscribe(ignored -> subscriptions.incrementAndGet())),
                    0)
            .expectSubscription()
            .thenAwait(Duration.ofSeconds(100))
            .thenRequest(1)
            .expectNextMatches(event -> "keep-alive".equals(event.comment()))
            .thenCancel()
            .verify();
        assertThat(subscriptions).hasValue(1);
    }

    @Test
    void customMapperControlsEventNamesPayloadAndErrorProtocol() {
        var mapper = new AgentSseEventMapper<String>() {
            @Override
            public ServerSentEvent<String> map(AgentStreamEvent event) {
                return ServerSentEvent.builder("business:" + event.executionId()).event("ready").build();
            }

            @Override
            public ServerSentEvent<String> mapError(Throwable error, String executionId) {
                return ServerSentEvent.builder("failed:" + executionId).event("problem").build();
            }
        };
        StepVerifier.create(sse.adapt(Flux.<AgentStreamEvent>just(new AgentStreamEvent.Start("a"))
            .concatWith(Flux.error(new IllegalStateException())), mapper)).assertNext(event -> {
                assertThat(event.event()).isEqualTo("ready");
                assertThat(event.data()).isEqualTo("business:a");
            }).assertNext(event -> {
                assertThat(event.event()).isEqualTo("problem");
                assertThat(event.data()).isEqualTo("failed:a");
            }).verifyComplete();
    }

    @Test
    void nativeFluxCanReuseDeliveryWithoutBeingConvertedToTextEvents() {
        StepVerifier.create(sse.adapt(Flux.just(42), value -> ServerSentEvent.builder(value).event("number").build(),
                error -> ServerSentEvent.builder(-1).event("failed").build()))
            .assertNext(event -> {
                assertThat(event.event()).isEqualTo("number");
                assertThat(event.data()).isEqualTo(42);
            })
            .verifyComplete();
    }

    @Test
    void mappingFailureCancelsSourceWithoutRetryingTheOperation() {
        var subscriptions = new AtomicInteger();
        var cancellations = new AtomicInteger();
        var source = Flux.just(1, 2)
            .doOnSubscribe(ignored -> subscriptions.incrementAndGet())
            .doOnCancel(cancellations::incrementAndGet);
        StepVerifier.create(sse.<Integer, String>adapt(source, value -> {
            throw new IllegalStateException("private-mapper-error");
        }, error -> ServerSentEvent.builder("safe-error").event("failed").build()))
            .expectNextMatches(event -> "failed".equals(event.event()))
            .verifyComplete();
        assertThat(subscriptions).hasValue(1);
        assertThat(cancellations).hasValue(1);
    }

    @Test
    void errorMappingFailureStillTerminatesHeartbeatAndPreservesTheFailure() {
        var failure = new IllegalStateException("error mapper failed");
        StepVerifier.withVirtualTime(() -> sse.<Integer, String>adapt(
                Mono.delay(Duration.ofMillis(1500)).flatMapMany(ignored -> Flux.error(new IllegalArgumentException())),
                value -> ServerSentEvent.builder("unused").build(), error -> {
                    throw failure;
                }))
            .thenAwait(Duration.ofSeconds(1))
            .expectNextMatches(event -> event.comment() != null)
            .thenAwait(Duration.ofMillis(500))
            .expectErrorMatches(error -> error == failure)
            .verify();
    }

    private AgentClient.Answer answer(String executionId) {
        var evidence = new ToolEvidence("private-tool", ToolEvidence.CALLBACK_SOURCE, Map.of(),
                Map.of("private-tool-output", "sensitive"), EvidenceRecord.Status.SUCCEEDED, Instant.now(), 1);
        return new AgentClient.Answer("最终回答", AnswerEvidenceStatus.TOOL_RESULT_AVAILABLE, "工具已执行。", List.of(evidence),
                executionId);
    }

}
