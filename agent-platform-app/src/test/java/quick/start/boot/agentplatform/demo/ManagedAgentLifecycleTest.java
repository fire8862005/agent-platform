package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.core.*;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

class ManagedAgentLifecycleTest {

    private final InMemoryAgentRegistry registry = new InMemoryAgentRegistry();

    private final List<AgentExecutionEvent> events = new CopyOnWriteArrayList<>();

    private final ExecutionMetadata metadata = ExecutionMetadata.forAgent("agent");

    private final ChatModel model = TestChatModels.create();

    private final ChatResponse response = new ChatResponse(List.of(new Generation(new AssistantMessage("answer"))));

    private AgentRuntime runtime() {
        var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(10), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP, events::add);
        var factory = new AgentClientFactory(executor, properties);
        registry.register(factory.builder("agent", ChatClient.builder(model))
            .toolResolver(ignored -> List.of())
            .evidencePolicy(new EvidencePolicy())
            .build());
        when(model.call(any(Prompt.class))).thenReturn(response);
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response));
        return new AgentRuntime(registry, properties);
    }

    @Test
    void syncResultIsAvailableInsideTheOwnedResourceAndReturnedAfterCleanup() {
        var calls = new CopyOnWriteArrayList<String>();
        var result = runtime().chatResponse(AgentRequest.builder("question")
            .metadata(metadata)
            .configure(request -> calls.add("configure"))
            .build(), () -> new AgentExecutionLifecycle<>() {
                public void onStart(AgentRequestContext context) {
                    assertThat(context.executionContext().metadata()).isEqualTo(metadata);
                    calls.add("start");
                }

                public void onResult(ChatClientResponse value) {
                    assertThat(value.chatResponse()).isSameAs(response);
                    calls.add("result");
                }

                public void onComplete() {
                    calls.add("complete");
                }

                public void close() {
                    calls.add("close");
                }
            });
        assertThat(result.chatResponse()).isSameAs(response);
        assertThat(calls).containsExactly("start", "configure", "result", "complete", "close");
        assertThat(events.getLast()).isInstanceOf(AgentExecutionEvent.Completed.class);
    }

    @Test
    void nativeStreamCreatesIndependentResourcesForEverySubscription() {
        var contexts = new CopyOnWriteArrayList<String>();
        var results = new AtomicInteger();
        var closed = new AtomicInteger();
        var stream = runtime().chatResponseStream(AgentRequest.builder("question").metadata(metadata).build(),
                () -> new AgentExecutionLifecycle<>() {
                    public void onStart(AgentRequestContext context) {
                        contexts.add(context.executionId());
                    }

                    public void onResult(ChatClientResponse value) {
                        assertThat(value.chatResponse()).isSameAs(response);
                        results.incrementAndGet();
                    }

                    public void close() {
                        closed.incrementAndGet();
                    }
                });
        assertThat(contexts).isEmpty();
        for (int i = 0; i < 2; i++) {
            assertThat(stream.blockLast().chatResponse()).isSameAs(response);
        }
        assertThat(contexts).hasSize(2).doesNotHaveDuplicates();
        assertThat(results).hasValue(2);
        assertThat(closed).hasValue(2);
    }

    @Test
    void startFailureSkipsModelAndStillReleasesPartialResources() {
        var runtime = runtime();
        var calls = new CopyOnWriteArrayList<String>();
        var rejected = new IllegalStateException("resource unavailable");
        assertThatThrownBy(() -> runtime.chatResponse(AgentRequest.builder("question")
            .metadata(metadata)
            .configure(request -> calls.add("configure"))
            .build(), () -> new AgentExecutionLifecycle<>() {
                public void onStart(AgentRequestContext context) {
                    throw rejected;
                }

                public void onError(Throwable error) {
                    calls.add("error");
                }

                public void close() {
                    calls.add("close");
                }
            })).hasStackTraceContaining("resource unavailable");
        verify(model, never()).call(any(Prompt.class));
        assertThat(calls).containsExactly("error", "close");
        assertThat(events.getLast()).isInstanceOf(AgentExecutionEvent.Failed.class);
    }

    @Test
    void resultFailureIsNotDeliveredAsASuccessfulNativeResponse() {
        var runtime = runtime();
        var closed = new AtomicInteger();
        StepVerifier.create(runtime.chatResponseStream(AgentRequest.builder("question").metadata(metadata).build(),
                () -> new AgentExecutionLifecycle<>() {
                    public void onResult(ChatClientResponse value) {
                        throw new IllegalStateException("commit failed");
                    }

                    public void close() {
                        closed.incrementAndGet();
                    }
                }))
            .expectErrorSatisfies(error -> assertThat(error).hasStackTraceContaining("commit failed"))
            .verify(Duration.ofSeconds(5));
        assertThat(closed).hasValue(1);
        assertThat(events).noneMatch(AgentExecutionEvent.Completed.class::isInstance);
        assertThat(events.getLast()).isInstanceOf(AgentExecutionEvent.Failed.class);
    }

    @Test
    void completionFailureFailsSynchronousDelivery() {
        var runtime = runtime();
        var closed = new AtomicInteger();
        var errors = new AtomicInteger();
        assertThatThrownBy(() -> runtime.chatResponse(AgentRequest.builder("question").metadata(metadata).build(),
                () -> new AgentExecutionLifecycle<>() {
                    public void onComplete() {
                        throw new IllegalStateException("transaction failed");
                    }

                    public void onError(Throwable error) {
                        errors.incrementAndGet();
                    }

                    public void close() {
                        closed.incrementAndGet();
                    }
                }))
            .hasStackTraceContaining("transaction failed");
        assertThat(closed).hasValue(1);
        assertThat(errors).hasValue(1);
        assertThat(events).noneMatch(AgentExecutionEvent.Completed.class::isInstance);
    }

    @Test
    void cancellationClosesTheNativeStreamResourceOnce() throws Exception {
        var runtime = runtime();
        var subscribed = new CountDownLatch(1);
        var closed = new CountDownLatch(1);
        var cancelled = new AtomicInteger();
        when(model.stream(any(Prompt.class)))
            .thenReturn(Flux.<ChatResponse>never().doOnSubscribe(ignored -> subscribed.countDown()));
        var subscription = runtime.chatResponseStream(AgentRequest.builder("question").metadata(metadata).build(),
                () -> new AgentExecutionLifecycle<>() {
                    public void onCancel() {
                        cancelled.incrementAndGet();
                    }

                    public void close() {
                        closed.countDown();
                    }
                })
            .subscribe();
        try {
            assertThat(subscribed.await(5, TimeUnit.SECONDS)).isTrue();
        }
        finally {
            subscription.dispose();
        }
        assertThat(closed.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(cancelled).hasValue(1);
    }

    @Test
    void missingDefinitionDoesNotAcquireLifecycleResources() {
        var runtime = runtime();
        var created = new AtomicInteger();
        assertThatThrownBy(() -> runtime.chatResponse(
                AgentRequest.builder("question").metadata(ExecutionMetadata.forAgent("missing")).build(), () -> {
                    created.incrementAndGet();
                    return new AgentExecutionLifecycle<>() {
                    };
                }))
            .hasStackTraceContaining("missing");
        assertThat(created).hasValue(0);
    }

}
