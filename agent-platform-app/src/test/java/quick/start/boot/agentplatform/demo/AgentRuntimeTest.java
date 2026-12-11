package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentRequest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import quick.start.boot.agentplatform.core.AgentExecutionEvent;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import quick.start.boot.agentplatform.springai.AgentAnswerHistory;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentNotFoundException;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentRuntime;
import quick.start.boot.agentplatform.springai.AgentRegistry;
import quick.start.boot.agentplatform.springai.AgentRequestValidationException;
import quick.start.boot.agentplatform.springai.AgentExecutionLifecycle;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AgentContentFormat;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import quick.start.boot.agentplatform.springai.InMemoryAgentRegistry;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import quick.start.boot.agentplatform.web.AgentSseSupport;
import quick.start.boot.agentplatform.web.config.AgentSseProperties;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

class AgentRuntimeTest {

    @Test
    void streamCarriesTheBusinessSelectedContentFormatToSseClients() {
        var model = TestChatModels.create();
        when(model.stream(any(Prompt.class))).thenReturn(Flux
            .just(new ChatResponse(List.of(new Generation(new AssistantMessage("[文档](https://example.com)"))))));
        var properties = properties(2000, Duration.ofSeconds(5));
        var events = new CopyOnWriteArrayList<AgentExecutionEvent>();
        var registry = new InMemoryAgentRegistry();
        registry.register(client("assistant", model, properties, events));
        var runtime = new AgentRuntime(registry, properties);

        var streamEvents = runtime.answerStream(
                AgentRequest.builder("请给我链接").agentId("assistant").contentFormat(AgentContentFormat.MARKDOWN).build())
            .collectList()
            .block(Duration.ofSeconds(5));

        assertThat(streamEvents)
            .anySatisfy(event -> assertThat(event).isInstanceOfSatisfying(AgentStreamEvent.Delta.class,
                    delta -> assertThat(delta.format()).isEqualTo(AgentContentFormat.MARKDOWN)));
    }

    @Test
    void routesNativeResponseAndMetadataWithoutImposingTextAnswerTypes() {
        var model = TestChatModels.create();
        var registry = new InMemoryAgentRegistry();
        var properties = properties(2000, Duration.ofSeconds(5));
        registry.register(client("native", model, properties, new CopyOnWriteArrayList<>()));
        var runtime = new AgentRuntime(registry, properties);
        var metadata = new ExecutionMetadata("native", "conversation", "subject", "tenant");
        var response = new ChatResponse(List.of(new Generation(new AssistantMessage("native response"))));
        when(model.call(any(Prompt.class))).thenReturn(response);
        var result = runtime.chatResponse(AgentRequest.builder("question").metadata(metadata).build(),
                () -> new AgentExecutionLifecycle<>() {
                    @Override
                    public void onStart(quick.start.boot.agentplatform.springai.AgentRequestContext context) {
                        assertThat(context.executionContext().metadata()).isEqualTo(metadata);
                    }
                });
        assertThat(result.chatResponse()).isSameAs(response);
        verify(model).call(any(Prompt.class));
        verify(model, never()).stream(any(Prompt.class));
    }

    private AgentProperties properties(int maxMessageLength, Duration lookupTimeout) {
        return new AgentProperties(maxMessageLength, 32000, "", Duration.ofMinutes(3), lookupTimeout, lookupTimeout);
    }

    private AgentClient client(String id, ChatModel model, AgentProperties properties,
            List<AgentExecutionEvent> events) {
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP, events::add);
        return new AgentClientFactory(executor, properties).builder(id, ChatClient.builder(model))
            .toolResolver(ignored -> List.of())
            .evidencePolicy(new EvidencePolicy())
            .build();
    }

    private AgentRuntime runtime(AgentRegistry registry, AgentProperties properties, List<AgentExecutionEvent> events) {
        return new AgentRuntime(registry, properties);
    }

    @Test
    void invalidMessagesFailImmediatelyBeforeRegistryAccessForBothEntrypoints() {
        var registry = mock(AgentRegistry.class);
        var events = new CopyOnWriteArrayList<AgentExecutionEvent>();
        var runtime = runtime(registry, properties(4, Duration.ofSeconds(5)), events);
        var metadata = ExecutionMetadata.forAgent("assistant");
        var configured = new AtomicInteger();
        var lifecycles = new AtomicInteger();
        for (String message : new String[] { null, "", " ", "abcde" }) {
            assertThatThrownBy(() -> runtime.answerStream(AgentRequest.builder(message).agentId("assistant").build()))
                .isInstanceOf(AgentRequestValidationException.class);
            assertThatThrownBy(() -> runtime.answerStream(AgentRequest.builder(message)
                .metadata(metadata)
                .configure(prompt -> configured.incrementAndGet())
                .build(), () -> {
                    lifecycles.incrementAndGet();
                    return new AgentExecutionLifecycle<>() {
                    };
                })).isInstanceOf(AgentRequestValidationException.class);
            assertThatThrownBy(() -> runtime.answer(AgentRequest.builder(message).agentId("assistant").build()))
                .isInstanceOf(AgentRequestValidationException.class);
        }
        verifyNoInteractions(registry);
        assertThat(events).isEmpty();
        assertThat(configured).hasValue(0);
        assertThat(lifecycles).hasValue(0);
    }

    @Test
    void invalidStreamRequestsReachTheHttp400HandlerBeforeSseAdaptation() throws Exception {
        var registry = mock(AgentRegistry.class);
        var runtime = runtime(registry, properties(4, Duration.ofSeconds(5)), new CopyOnWriteArrayList<>());
        var sse = new AgentSseSupport(new AgentSseProperties(Duration.ZERO));
        @RestController
        class StreamController {

            @PostMapping(value = "/runtime/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
            public Flux<ServerSentEvent<AgentSsePayload>> stream(@RequestBody Map<String, String> body) {
                return sse.adapt(
                        runtime.answerStream(AgentRequest.builder(body.get("message")).agentId("assistant").build()));
            }

        }
        var mvc = MockMvcBuilders.standaloneSetup(new StreamController())
            .setControllerAdvice(new ApiExceptionHandler())
            .build();
        for (String body : List.of("{}", "{\"message\":\"\"}", "{\"message\":\"abcde\"}")) {
            mvc.perform(post("/runtime/stream").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        }
        verifyNoInteractions(registry);
    }

    @Test
    void blockingRegistryQueriesAreLazyAndLeaveTheSubscriberSchedulerFree() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var callerFree = new CountDownLatch(1);
        var lookupThread = new AtomicReference<Thread>();
        var lookupWasNonBlocking = new AtomicReference<Boolean>();
        var model = TestChatModels.create();
        when(model.stream(any(Prompt.class))).thenReturn(Flux.empty());
        var settings = properties(2000, Duration.ofSeconds(10));
        var client = client("assistant", model, settings, new CopyOnWriteArrayList<>());
        var runtime = runtime(id -> {
            lookupThread.set(Thread.currentThread());
            lookupWasNonBlocking.set(Schedulers.isInNonBlockingThread());
            entered.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("registry not released");
                }
            }
            catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(failure);
            }
            return Optional.of(client);
        }, settings, new CopyOnWriteArrayList<>());
        var caller = Schedulers.newSingle("runtime-subscriber");
        var stream = runtime.answerStream(AgentRequest.builder("question").agentId("assistant").build());
        assertThat(lookupThread).hasValue(null);
        var result = stream.subscribeOn(caller).collectList().toFuture();
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            caller.schedule(callerFree::countDown);
            assertThat(callerFree.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(lookupWasNonBlocking).hasValue(false);
            assertThat(lookupThread.get().getName()).startsWith("boundedElastic-");
            release.countDown();
            assertThat(result.get(5, TimeUnit.SECONDS)).extracting(Object::getClass)
                .containsExactly(AgentStreamEvent.Start.class, AgentStreamEvent.Complete.class);
        }
        finally {
            release.countDown();
            result.cancel(true);
            caller.dispose();
        }
    }

    @Test
    void registryTimeoutDoesNotStartAnExecutionOrDeliverALateClient() throws Exception {
        var model = TestChatModels.create();
        var settings = properties(2000, Duration.ofMillis(250));
        var events = new CopyOnWriteArrayList<AgentExecutionEvent>();
        var client = client("assistant", model, settings, events);
        var finished = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var lifecycleCalls = new AtomicInteger();
        var runtime = runtime(id -> {
            try {
                release.await(10, TimeUnit.SECONDS);
            }
            catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
            }
            finally {
                finished.countDown();
            }
            return Optional.of(client);
        }, settings, events);
        try {
            StepVerifier.create(runtime.answerStream(
                    AgentRequest.builder("question").metadata(ExecutionMetadata.forAgent("assistant")).build(), () -> {
                        lifecycleCalls.incrementAndGet();
                        return new AgentExecutionLifecycle<>() {
                        };
                    }))
                .expectError(TimeoutException.class)
                .verify(Duration.ofSeconds(5));
            assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(events).isEmpty();
            assertThat(lifecycleCalls).hasValue(0);
            verify(model, never()).call(any(Prompt.class));
            verify(model, never()).stream(any(Prompt.class));
        }
        finally {
            release.countDown();
        }
    }

    @Test
    void cancellingARegistryQueryDoesNotStartAModelExecution() throws Exception {
        var entered = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var model = TestChatModels.create();
        var events = new CopyOnWriteArrayList<AgentExecutionEvent>();
        var settings = properties(2000, Duration.ofSeconds(10));
        var client = client("assistant", model, settings, events);
        var runtime = runtime(id -> {
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            }
            catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
            }
            finally {
                finished.countDown();
            }
            return Optional.of(client);
        }, settings, events);
        var error = new AtomicReference<Throwable>();
        var subscription = runtime.answerStream(AgentRequest.builder("question").agentId("assistant").build())
            .subscribe(ignored -> {
            }, error::set);
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            subscription.dispose();
            assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(error).hasValue(null);
            assertThat(events).isEmpty();
            verify(model, never()).call(any(Prompt.class));
            verify(model, never()).stream(any(Prompt.class));
        }
        finally {
            release.countDown();
            subscription.dispose();
        }
    }

    @Test
    void routesByRegisteredAgentClient() {
        ChatModel model = TestChatModels.create();
        when(model.call(any(Prompt.class)))
            .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("来自注册 Agent")))));
        AgentProperties properties = new AgentProperties(2000, 32000, "", Duration.ofMinutes(3), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        AgentRequestExecutor executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        AgentClientFactory factory = new AgentClientFactory(executor, properties);
        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();
        registry.register(factory.builder("lingclaw", ChatClient.builder(model))
            .toolResolver(ignored -> List.of())
            .evidencePolicy(new EvidencePolicy())
            .build());

        AgentRuntime runtime = new AgentRuntime(registry, properties);

        assertThat(runtime.answer(AgentRequest.builder("你好").agentId("lingclaw").build()).answer())
            .isEqualTo("来自注册 Agent");
    }

    @Test
    void missingAgentFailsAtRuntimeBoundary() {
        AgentProperties properties = new AgentProperties(2000, 32000, "", Duration.ofMinutes(3), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        AgentRuntime runtime = new AgentRuntime(new InMemoryAgentRegistry(), properties);

        assertThatThrownBy(() -> runtime.answer(AgentRequest.builder("你好").agentId("missing").build()))
            .isInstanceOf(AgentNotFoundException.class)
            .hasMessageContaining("agent not found: missing", "AgentClient", "AgentRegistry",
                    "ChatClient beans are not registered automatically");
    }

    @Test
    void duplicateRegistrationRequiresExplicitReplacement() {
        ChatModel model = TestChatModels.create();
        var properties = properties(2000, Duration.ofSeconds(5));
        AgentClient client = client("same", model, properties, new CopyOnWriteArrayList<>());
        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();

        registry.register(client);

        assertThatThrownBy(() -> registry.register(client)).isInstanceOf(IllegalStateException.class)
            .hasMessage("agent already registered: same");
    }

    @Test
    void mismatchedRegistryClientIdFailsFast() {
        var properties = properties(2000, Duration.ofSeconds(5));
        var client = client("actual", TestChatModels.create(), properties, new CopyOnWriteArrayList<>());
        var runtime = new AgentRuntime(id -> Optional.of(client), properties);

        assertThatThrownBy(() -> runtime.answer(AgentRequest.builder("你好").agentId("expected").build()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("expected")
            .hasMessageContaining("actual");
    }

    @Test
    void routedClientPreservesAutoHistoryAndDynamicRegistrySwap() {
        var properties = properties(2000, Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        var factory = new AgentClientFactory(executor, properties);
        var committed = new CopyOnWriteArrayList<String>();
        AgentAnswerHistory history = new AgentAnswerHistory() {
            @Override
            public void validate(AgentRequest request) {
                if (request.metadata().conversationId() == null) {
                    throw new IllegalArgumentException("conversationId required");
                }
            }

            @Override
            public Session open(AgentRequest request,
                    quick.start.boot.agentplatform.springai.AgentPreparationContext context) {
                return new Session() {
                    @Override
                    public List<org.springframework.ai.chat.messages.Message> messages() {
                        return List.of();
                    }

                    @Override
                    public void commit(AgentClient.Answer answer,
                            quick.start.boot.agentplatform.springai.AgentPreparationContext commitContext) {
                        committed.add(request.metadata().agentId() + ":" + answer.answer());
                    }
                };
            }
        };
        var firstModel = TestChatModels.create();
        when(firstModel.call(any(Prompt.class)))
            .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("v1")))));
        var secondModel = TestChatModels.create();
        when(secondModel.call(any(Prompt.class)))
            .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("v2")))));
        var registry = new InMemoryAgentRegistry();
        registry.register(factory.builder("support", ChatClient.builder(firstModel)).answerHistory(history).build());
        var runtime = new AgentRuntime(registry, properties);
        var metadata = new ExecutionMetadata("support", "conv-1", "user-1", "tenant-1");

        assertThat(runtime.answer(AgentRequest.builder("first").metadata(metadata).build()).answer()).isEqualTo("v1");
        registry.replace(factory.builder("support", ChatClient.builder(secondModel)).answerHistory(history).build());
        assertThat(runtime.answer(AgentRequest.builder("second").metadata(metadata).build()).answer()).isEqualTo("v2");
        assertThat(committed).containsExactly("support:v1", "support:v2");
    }

}
