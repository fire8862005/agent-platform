package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.core.*;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ExecutionContextEventsTest {

    private final AgentProperties properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(10),
            Duration.ofSeconds(5), Duration.ofSeconds(5));

    private final List<AgentExecutionEvent> events = new CopyOnWriteArrayList<>();

    private final ExecutionMetadata metadata = new ExecutionMetadata("assistant", "conversation", "subject", "tenant");

    private AgentRequestExecutor executor(AgentProperties settings, ExecutionEventSink sink) {
        return new AgentRequestExecutor(request -> List.of(), new ObjectMapper(), settings, ObservationRegistry.NOOP,
                sink);
    }

    private ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    @Test
    void runtimeCarriesMetadataThroughLifecycleResolverAndNativeToolContext() {
        var model = TestChatModels.create();
        var seen = new CopyOnWriteArrayList<ExecutionContext>();
        var tool = new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("query").description("query").inputSchema("{}").build();
            }

            public String call(String input) {
                throw new AssertionError("ToolContext required");
            }

            public String call(String input, ToolContext context) {
                seen.add(AgentRequestContext.fromContext(context.getContext()).executionContext());
                assertThat(context.getContext()).containsEntry("business", "value");
                return "result";
            }
        };
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            var options = (ToolCallingChatOptions) invocation.<Prompt>getArgument(0).getOptions();
            assertThat(options.getToolCallbacks().getFirst().call("{}", new ToolContext(options.getToolContext())))
                .isEqualTo("result");
            return response("answer");
        });
        var registry = new InMemoryAgentRegistry();
        var advisor = new CallAdvisor() {
            public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
                seen.add(AgentRequestContext.from(request).executionContext());
                return chain.nextCall(request);
            }

            public String getName() {
                return "context-reader";
            }

            public int getOrder() {
                return 0;
            }
        };
        var factory = new AgentClientFactory(executor(properties, events::add), properties);
        registry.register(factory.builder("assistant", ChatClient.builder(model).defaultAdvisors(advisor))
            .toolResolver(request -> {
                seen.add(AgentRequestContext.fromContext(request.context()).executionContext());
                return List.of(tool);
            })
            .evidencePolicy(new EvidencePolicy())
            .build());
        var runtime = new AgentRuntime(registry, properties);
        var result = runtime.answer(AgentRequest.builder("question")
            .metadata(metadata)
            .toolContext(Map.of("business", "value"))
            .configure(
                    prompt -> prompt.advisors(spec -> spec.param(AgentRequestContext.ADVISOR_CONTEXT_KEY, "untrusted")))
            .build(), () -> new AgentExecutionLifecycle<>() {
                public void onStart(AgentRequestContext context) {
                    seen.add(context.executionContext());
                }
            });

        assertThat(seen).hasSize(4).allSatisfy(context -> {
            assertThat(context.metadata()).isEqualTo(metadata);
            assertThat(context.executionId()).isEqualTo(result.executionId());
        });
        assertThat(events).extracting(Object::getClass)
            .containsExactly(AgentExecutionEvent.Started.class, AgentExecutionEvent.ToolStarted.class,
                    AgentExecutionEvent.ToolCompleted.class, AgentExecutionEvent.Completed.class);
        assertThat(events).extracting(AgentExecutionEvent::sequence).containsExactly(1L, 2L, 3L, 4L);
        var started = (AgentExecutionEvent.ToolStarted) events.get(1);
        var completed = (AgentExecutionEvent.ToolCompleted) events.get(2);
        assertThat(completed.toolCallId()).isEqualTo(started.toolCallId());
        assertThat(completed.status()).isEqualTo(EvidenceRecord.Status.SUCCEEDED);
    }

    @Test
    void streamsResolveDefinitionsLazilyAndGiveEachSubscriptionItsOwnIdentity() {
        var model = TestChatModels.create();
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response("first")));
        var factory = new AgentClientFactory(executor(properties, events::add), properties);
        var registry = new InMemoryAgentRegistry();
        var runtime = new AgentRuntime(registry, properties);
        var input = new java.util.HashMap<String, Object>();
        input.put("business", "snapshot");
        var stream = runtime
            .answerStream(AgentRequest.builder("question").metadata(metadata).toolContext(input).build());
        input.put("business", "changed");
        assertThat(events).isEmpty();
        registry.register(factory.builder("assistant", ChatClient.builder(model)).toolResolver(request -> {
            assertThat(request.context()).containsEntry("business", "snapshot");
            return List.of();
        }).evidencePolicy(new EvidencePolicy()).build());
        var first = stream.collectList().block(Duration.ofSeconds(5));
        var replacement = TestChatModels.create();
        when(replacement.stream(any(Prompt.class))).thenReturn(Flux.just(response("second")));
        registry.replace(factory.builder("assistant", ChatClient.builder(replacement))
            .toolResolver(ignored -> List.of())
            .evidencePolicy(new EvidencePolicy())
            .build());
        var second = stream.collectList().block(Duration.ofSeconds(5));

        assertThat(first.get(0).executionId()).isNotEqualTo(second.get(0).executionId());
        assertThat(((AgentStreamEvent.Delta) first.get(1)).text()).isEqualTo("first");
        assertThat(((AgentStreamEvent.Delta) second.get(1)).text()).isEqualTo("second");
        assertThat(events).extracting(AgentExecutionEvent::sequence).containsExactly(1L, 2L, 3L, 1L, 2L, 3L);
        assertThat(events).allSatisfy(event -> assertThat(event.context().metadata()).isEqualTo(metadata));
    }

    @Test
    void blockedTextNeverEntersTheExecutionEventStream() {
        var model = TestChatModels.create();
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response("private draft")));
        var service = new AgentClientFactory(executor(properties, events::add), properties)
            .builder("strict", ChatClient.builder(model))
            .evidencePolicy(new StrictEvidencePolicy())
            .build();
        service.answerStream(AgentRequest.builder("question").build()).collectList().block(Duration.ofSeconds(5));
        assertThat(events).extracting(Object::getClass)
            .containsExactly(AgentExecutionEvent.Started.class, AgentExecutionEvent.Completed.class);
        assertThat(((AgentExecutionEvent.Completed) events.getLast()).blocked()).isTrue();
    }

    @Test
    void observerFailuresCannotChangeSuccessButLifecycleCommitFailuresDo() {
        var executor = executor(properties, event -> {
            events.add(event);
            throw new IllegalStateException("sink offline");
        });
        String result = executor.call(context -> "answer");
        assertThat(result).isEqualTo("answer");
        assertThat(events.getLast()).isInstanceOf(AgentExecutionEvent.Completed.class);
        events.clear();
        assertThatThrownBy(() -> executor.call(context -> "answer", () -> new AgentExecutionLifecycle<String>() {
            public void onComplete() {
                throw new IllegalStateException("database commit failed");
            }
        })).isInstanceOf(AgentExecutionException.class);
        assertThat(events).extracting(Object::getClass)
            .containsExactly(AgentExecutionEvent.Started.class, AgentExecutionEvent.Failed.class);
        assertThat(events.getLast().toString()).doesNotContain("database commit failed", "sink offline");
    }

    @Test
    void failureAndTimeoutProduceOneFailedTerminal() {
        var executor = executor(properties, events::add);
        StepVerifier.create(executor.stream(context -> Flux.error(new IllegalArgumentException("secret"))))
            .expectError(AgentExecutionException.class)
            .verify(Duration.ofSeconds(5));
        assertThat(events).extracting(Object::getClass)
            .containsExactly(AgentExecutionEvent.Started.class, AgentExecutionEvent.Failed.class);
        assertThat(((AgentExecutionEvent.Failed) events.getLast()).timedOut()).isFalse();
        assertThat(events.toString()).doesNotContain("secret");
        events.clear();
        var settings = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofMillis(40),
                Duration.ofMillis(40));
        StepVerifier.create(executor(settings, events::add).stream(context -> Flux.never()))
            .expectError(AgentExecutionException.class)
            .verify(Duration.ofSeconds(5));
        assertThat(events).extracting(Object::getClass)
            .containsExactly(AgentExecutionEvent.Started.class, AgentExecutionEvent.Failed.class);
        assertThat(((AgentExecutionEvent.Failed) events.getLast()).timedOut()).isTrue();
    }

    @Test
    void cancellationSuppressesLateToolCompletion() throws Exception {
        var terminal = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var done = new CountDownLatch(1);
        var callbackFailure = new AtomicReference<Throwable>();
        var executor = executor(properties, event -> {
            events.add(event);
            if (event instanceof AgentExecutionEvent.Cancelled) {
                terminal.countDown();
            }
        });
        var subscription = executor.stream(context -> {
            var tool = context.wrap(new ToolCallback() {
                public ToolDefinition getToolDefinition() {
                    return ToolDefinition.builder().name("slow").description("slow").inputSchema("{}").build();
                }

                public String call(String input) {
                    started.countDown();
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("tool not released");
                        }
                    }
                    catch (InterruptedException failure) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(failure);
                    }
                    return "done";
                }
            });
            Thread.ofVirtual().start(() -> {
                try {
                    tool.call("{}");
                }
                catch (Throwable failure) {
                    callbackFailure.set(failure);
                }
                finally {
                    done.countDown();
                }
            });
            return Flux.never();
        }).subscribe();
        try {
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            subscription.dispose();
            assertThat(terminal.await(5, TimeUnit.SECONDS)).isTrue();
        }
        finally {
            release.countDown();
            subscription.dispose();
        }
        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(callbackFailure).hasValue(null);
        assertThat(events).extracting(Object::getClass)
            .containsExactly(AgentExecutionEvent.Started.class, AgentExecutionEvent.ToolStarted.class,
                    AgentExecutionEvent.Cancelled.class);
    }

    @Test
    void concurrentExecutionsKeepTheirMetadataAndSequencesSeparate() {
        var executor = executor(properties, events::add);
        var results = Flux.range(0, 12).flatMap(index -> {
            var request = new ExecutionMetadata("agent-" + index, "conversation-" + index, "subject-" + index, null);
            return executor.stream(request,
                    context -> Flux.just(context.executionContext()).delayElements(Duration.ofMillis(5)), null,
                    ignored -> List.of());
        }).collectList().block(Duration.ofSeconds(5));
        assertThat(results).hasSize(12);
        assertThat(results).extracting(ExecutionContext::executionId).doesNotHaveDuplicates();
        for (var context : results) {
            var own = events.stream()
                .filter(event -> event.context().executionId().equals(context.executionId()))
                .toList();
            assertThat(own).extracting(AgentExecutionEvent::context).containsOnly(context);
            assertThat(own).extracting(AgentExecutionEvent::sequence).containsExactly(1L, 2L);
            assertThat(own).extracting(Object::getClass)
                .containsExactly(AgentExecutionEvent.Started.class, AgentExecutionEvent.Completed.class);
        }
    }

    @Test
    void recoveredToolFailureKeepsItsOwnFailedEvent() {
        var executor = executor(properties, events::add);
        executor.call(context -> {
            var tool = context.wrap(new ToolCallback() {
                public ToolDefinition getToolDefinition() {
                    return ToolDefinition.builder().name("fails").description("fails").inputSchema("{}").build();
                }

                public String call(String input) {
                    throw new IllegalStateException("private tool response");
                }
            });
            assertThatThrownBy(() -> tool.call("{}")).isInstanceOf(IllegalStateException.class);
            return "recovered";
        });
        assertThat(events).extracting(Object::getClass)
            .containsExactly(AgentExecutionEvent.Started.class, AgentExecutionEvent.ToolStarted.class,
                    AgentExecutionEvent.ToolCompleted.class, AgentExecutionEvent.Completed.class);
        assertThat(((AgentExecutionEvent.ToolCompleted) events.get(2)).status())
            .isEqualTo(EvidenceRecord.Status.FAILED);
        assertThat(events.toString()).doesNotContain("private tool response");
    }

    @Test
    void synchronousDeadlineCarriesExplicitContextAcrossThreadsAndReportsTimeout() {
        var settings = new AgentProperties(2000, 32000, "", Duration.ofMillis(100), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = executor(settings, events::add);
        var caller = Thread.currentThread();
        var result = executor.call(metadata, context -> {
            assertThat(Thread.currentThread()).isNotSameAs(caller);
            return context.executionContext();
        }, null, ignored -> List.of());
        assertThat(result.metadata()).isEqualTo(metadata);
        events.clear();
        assertThatThrownBy(() -> executor.call(metadata, context -> {
            try {
                new CountDownLatch(1).await(5, TimeUnit.SECONDS);
            }
            catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
            }
            return context.executionContext();
        }, null, ignored -> List.of())).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(java.util.concurrent.TimeoutException.class);
        assertThat(events).extracting(Object::getClass)
            .containsExactly(AgentExecutionEvent.Started.class, AgentExecutionEvent.Failed.class);
        assertThat(((AgentExecutionEvent.Failed) events.getLast()).timedOut()).isTrue();
    }

}
