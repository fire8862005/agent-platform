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
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentDefinition;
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
        var registry = new InMemoryAgentRegistry();
        registry.register(new AgentDefinition("assistant", ChatClient.builder(model).build(), ignored -> List.of(),
                new EvidencePolicy()));
        var runtime = runtime(registry, properties(2000, Duration.ofSeconds(5)), new CopyOnWriteArrayList<>());

        var events = runtime.answerStream(
                AgentRequest.builder("请给我链接").agentId("assistant").contentFormat(AgentContentFormat.MARKDOWN).build())
            .collectList()
            .block(Duration.ofSeconds(5));

        assertThat(events).anySatisfy(event -> assertThat(event).isInstanceOfSatisfying(AgentStreamEvent.Delta.class,
                delta -> assertThat(delta.format()).isEqualTo(AgentContentFormat.MARKDOWN)));
    }

    @Test
    void routesNativeResponseAndMetadataWithoutImposingTextAnswerTypes() {
        var model = TestChatModels.create();
        var registry = new InMemoryAgentRegistry();
        var properties = properties(2000, Duration.ofSeconds(5));
        registry.register(new AgentDefinition("native", ChatClient.builder(model).build(), ignored -> List.of(),
                new EvidencePolicy()));
        var runtime = runtime(registry, properties, new CopyOnWriteArrayList<>());
        var metadata = new ExecutionMetadata("native", "conversation", "subject", "tenant", "D:/work");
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

    private AgentRuntime runtime(AgentRegistry registry, AgentProperties properties, List<AgentExecutionEvent> events) {
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP, events::add);
        return new AgentRuntime(registry, new AgentClientFactory(executor, properties));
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
        var definition = new AgentDefinition("assistant", ChatClient.builder(model).build(), ignored -> List.of(),
                new EvidencePolicy());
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
            return Optional.of(definition);
        }, properties(2000, Duration.ofSeconds(10)), new CopyOnWriteArrayList<>());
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
    void registryTimeoutDoesNotStartAnExecutionOrDeliverALateDefinition() throws Exception {
        var model = TestChatModels.create();
        var definition = new AgentDefinition("assistant", ChatClient.builder(model).build(), ignored -> List.of(),
                new EvidencePolicy());
        var finished = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var events = new CopyOnWriteArrayList<AgentExecutionEvent>();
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
            return Optional.of(definition);
        }, properties(2000, Duration.ofMillis(250)), events);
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
        var definition = new AgentDefinition("assistant", ChatClient.builder(model).build(), ignored -> List.of(),
                new EvidencePolicy());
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
            return Optional.of(definition);
        }, properties(2000, Duration.ofSeconds(10)), events);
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
    void routesByRegisteredAgentDefinition() {
        ChatModel model = TestChatModels.create();
        when(model.call(any(Prompt.class)))
            .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("来自注册 Agent")))));
        AgentProperties properties = new AgentProperties(2000, 32000, "", Duration.ofMinutes(3), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        AgentRequestExecutor executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        AgentClientFactory factory = new AgentClientFactory(executor, properties);
        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();
        registry.register(new AgentDefinition("lingclaw", ChatClient.builder(model).build(), ignored -> List.of(),
                new EvidencePolicy()));

        AgentRuntime runtime = new AgentRuntime(registry, factory);

        assertThat(runtime.answer(AgentRequest.builder("你好").agentId("lingclaw").build()).answer())
            .isEqualTo("来自注册 Agent");
    }

    @Test
    void missingAgentFailsAtRuntimeBoundary() {
        AgentProperties properties = new AgentProperties(2000, 32000, "", Duration.ofMinutes(3), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        AgentRequestExecutor executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        AgentRuntime runtime = new AgentRuntime(new InMemoryAgentRegistry(),
                new AgentClientFactory(executor, properties));

        assertThatThrownBy(() -> runtime.answer(AgentRequest.builder("你好").agentId("missing").build()))
            .isInstanceOf(AgentNotFoundException.class)
            .hasMessageContaining("agent not found: missing", "AgentDefinition", "AgentRegistry",
                    "ChatClient beans are not registered automatically");
    }

    @Test
    void duplicateRegistrationRequiresExplicitReplacement() {
        ChatModel model = TestChatModels.create();
        AgentDefinition definition = new AgentDefinition("same", ChatClient.builder(model).build(),
                ignored -> List.of(), new EvidencePolicy());
        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();

        registry.register(definition);

        assertThatThrownBy(() -> registry.register(definition)).isInstanceOf(IllegalStateException.class)
            .hasMessage("agent already registered: same");
    }

}
