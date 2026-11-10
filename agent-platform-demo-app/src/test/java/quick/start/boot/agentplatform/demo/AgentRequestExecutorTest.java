package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.ToolEvidence;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentRequestContext;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentToolRequest;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AgentRequestExecutorTest {

    private final ObservationRegistry observations = ObservationRegistry.create();

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private final AgentProperties properties = new AgentProperties(1, 1, "", Duration.ofSeconds(5),
            Duration.ofSeconds(5), Duration.ofSeconds(5));

    private AgentRequestExecutor executor(AgentProperties settings) {
        observations.observationConfig().observationHandler(new DefaultMeterObservationHandler(meters));
        return new AgentRequestExecutor(request -> {
            throw new AssertionError("原生工具包装不应调用 resolver");
        }, new ObjectMapper(), settings, observations);
    }

    private ChatResponse response(String text) {
        return ChatResponse.builder()
            .generations(List.of(new Generation(new AssistantMessage(text))))
            .metadata("provider-key", "preserved")
            .build();
    }

    @Test
    void nativeResponsesAndStructuredOutputKeepTheirTypesWithoutTextFacadeLimits() {
        var executor = executor(properties);
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(response("{\"total\":42}"));
        var client = ChatClient.builder(model).build();

        ChatResponse raw = executor
            .call(ctx -> client.prompt().messages(new UserMessage("完全由业务构造的消息，不受文本便捷入口的单字限制")).call().chatResponse());
        assertThat(raw.getMetadata().<String>get("provider-key")).isEqualTo("preserved");
        Summary result = executor.call(ctx -> client.prompt().user("结构化输出").call().entity(Summary.class));
        assertThat(result).isEqualTo(new Summary(42));
        assertThat(meters.get("agent.execution").tag("outcome", "succeeded").timer().count()).isEqualTo(2);
    }

    @Test
    void nativeResponseStreamHasNoFacadeStartSummaryOrEvidenceFilter() {
        var executor = executor(properties);
        var model = mock(ChatModel.class);
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response("first"), response("second")));
        var client = ChatClient.builder(model).build();

        StepVerifier.create(executor.stream(ctx -> client.prompt().user("业务消息").stream().chatResponse()))
            .assertNext(result -> {
                assertThat(result.getResult().getOutput().getText()).isEqualTo("first");
                assertThat(result.getMetadata().<String>get("provider-key")).isEqualTo("preserved");
            })
            .assertNext(result -> assertThat(result.getResult().getOutput().getText()).isEqualTo("second"))
            .verifyComplete();
    }

    @Test
    void nativeCallbacksAndProvidersCanCollectEvidenceWithoutToolSelection() {
        var executor = executor(properties);
        var callback = tool("native.query");
        var evidence = executor.call(ctx -> {
            assertThat(ctx.wrap(callback).call("{}")).isEqualTo("{}");
            var provider = ctx.wrap(ToolCallbackProvider.from(callback));
            provider.getToolCallbacks()[0].call("{}");
            return ctx.evidence();
        });
        assertThat(evidence).hasSize(2).allSatisfy(item -> {
            assertThat(item).isInstanceOfSatisfying(ToolEvidence.class, tool -> {
                assertThat(tool.tool()).isEqualTo("native.query");
                assertThat(tool.status()).isEqualTo(EvidenceRecord.Status.SUCCEEDED);
            });
        });
    }

    @Test
    void resolverIsOptionalAndSelectedCallbacksUseTheSameEvidenceTrace() {
        var executor = new AgentRequestExecutor(request -> {
            assertThat(request.context()).containsEntry("domain", "orders");
            return List.of(tool("selected.query"));
        }, new ObjectMapper(), properties, observations);
        executor.call(ctx -> {
            ctx.selectTools(new AgentToolRequest("选择订单", Map.of("domain", "orders")))[0].call("{}");
            assertThat(ctx.evidence()).hasSize(1);
            return null;
        });
    }

    @Test
    void failuresAlwaysPropagateWithExecutionIdAndEvidence() {
        var executor = executor(properties);
        var expected = new IllegalStateException("private-detail");
        for (boolean executeTool : List.of(false, true)) {
            assertThatThrownBy(() -> executor.call(ctx -> {
                if (executeTool) {
                    ctx.wrap(tool("query")).call("{}");
                }
                throw expected;
            })).isInstanceOfSatisfying(AgentExecutionException.class, error -> {
                assertThat(error.executionId()).isNotBlank();
                assertThat(error.getCause()).isSameAs(expected);
                assertThat(error.evidence()).hasSize(executeTool ? 1 : 0);
            });
        }
    }

    @Test
    void failedToolEvidenceSurvivesStreamingFailure() {
        var executor = executor(properties);
        var callback = tool("failed.query");
        when(callback.call("{}")).thenThrow(new IllegalStateException("private-detail"));
        StepVerifier.create(executor.stream(ctx -> Flux.defer(() -> {
            ctx.wrap(callback).call("{}");
            return Flux.just("unreachable");
        })))
            .expectErrorSatisfies(
                    error -> assertThat(error).isInstanceOfSatisfying(AgentExecutionException.class, failure -> {
                        assertThat(failure.evidence()).singleElement()
                            .isInstanceOfSatisfying(ToolEvidence.class, item -> {
                                assertThat(item.status()).isEqualTo(EvidenceRecord.Status.FAILED);
                                assertThat(item.result().toString()).doesNotContain("private-detail");
                            });
                    }))
            .verify(Duration.ofSeconds(5));
    }

    @Test
    void syncExecutionTimeoutRetainsEvidenceWithoutReportingSuccess() {
        var executor = executor(new AgentProperties(2000, 32000, "", Duration.ofMillis(100), Duration.ofSeconds(5),
                Duration.ofSeconds(5)));
        var finished = new CountDownLatch(1);
        assertThatThrownBy(() -> executor.call(ctx -> {
            ctx.wrap(tool("query")).call("{}");
            try {
                new CountDownLatch(1).await();
                return "unreachable";
            }
            catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return "interrupted";
            }
            finally {
                finished.countDown();
            }
        })).isInstanceOfSatisfying(AgentExecutionException.class, failure -> {
            assertThat(failure.getCause()).isInstanceOf(java.util.concurrent.TimeoutException.class);
            assertThat(failure.evidence()).hasSize(1);
        });
        assertThat(meters.get("agent.execution").tag("outcome", "timed_out").timer().count()).isEqualTo(1);
        assertThat(meters.find("agent.execution").tag("outcome", "succeeded").timer()).isNull();
        try {
            assertThat(finished.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
        catch (InterruptedException error) {
            throw new AssertionError(error);
        }
    }

    @Test
    void syncExecutionUsesWorkerAndKeepsParentObservation() {
        var executor = executor(properties);
        var parent = Observation.start("parent", observations);
        var callingThread = Thread.currentThread();
        try (var scope = parent.openScope()) {
            executor.call(ctx -> {
                assertThat(Thread.currentThread()).isNotSameAs(callingThread);
                assertThat(observations.getCurrentObservation().getContextView().getParentObservation())
                    .isSameAs(parent);
                return "done";
            });
        }
        finally {
            parent.stop();
        }
    }

    @Test
    void streamingSubscriptionAndCancellationHaveIndependentScopesAndOneTerminalObservation() {
        var executor = executor(properties);
        var scopes = new CopyOnWriteArrayList<AgentRequestContext>();
        var cancelled = new AtomicBoolean();
        var stream = executor.stream(ctx -> {
            scopes.add(ctx);
            return Flux.<String>never().doOnCancel(() -> cancelled.set(true));
        });
        assertThat(scopes).isEmpty();
        for (int index = 0; index < 2; index++) {
            StepVerifier.create(stream).thenAwait(Duration.ofMillis(50)).thenCancel().verify(Duration.ofSeconds(5));
        }
        assertThat(cancelled).isTrue();
        assertThat(scopes).hasSize(2);
        assertThat(scopes.getFirst().executionId()).isNotEqualTo(scopes.getLast().executionId());
        assertThat(meters.get("agent.execution").tag("outcome", "cancelled").timer().count()).isEqualTo(2);
    }

    @Test
    void syncNullAndStreamingEmptyResultsStillCompleteOnce() {
        var executor = executor(properties);
        String result = executor.call(ctx -> null);
        assertThat(result).isNull();
        StepVerifier.create(executor.stream(ctx -> Flux.empty())).verifyComplete();
        assertThat(meters.get("agent.execution").tag("mode", "sync").timer().count()).isEqualTo(1);
        assertThat(meters.get("agent.execution").tag("mode", "stream").timer().count()).isEqualTo(1);
    }

    private ToolCallback tool(String name) {
        var callback = mock(ToolCallback.class);
        when(callback.getToolDefinition())
            .thenReturn(ToolDefinition.builder().name(name).description(name).inputSchema("{}").build());
        when(callback.call("{}")).thenReturn("{}");
        return callback;
    }

    public record Summary(int total) {
    }

}
