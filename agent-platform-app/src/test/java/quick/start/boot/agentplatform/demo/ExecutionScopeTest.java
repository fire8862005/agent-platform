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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ExecutionScopeTest {

    private final AtomicInteger calls = new AtomicInteger();

    private final AgentProperties properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5),
            Duration.ofSeconds(5), Duration.ofSeconds(5));

    @ParameterizedTest
    @ValueSource(
            strings = { "client.text", "client.textStream", "client.native", "client.nativeStream", "client.entity",
                    "runtime.text", "runtime.textStream", "runtime.native", "runtime.nativeStream", "runtime.entity" })
    void everyChatEntryConsumesTheScopeRoundBudget(String entry) {
        var model = TestChatModels.create();
        var response = new ChatResponse(List.of(new Generation(new AssistantMessage("{\"value\":\"ok\"}"))));
        when(model.call(any(Prompt.class))).thenAnswer(call -> {
            calls.incrementAndGet();
            return response;
        });
        when(model.stream(any(Prompt.class))).thenAnswer(call -> {
            calls.incrementAndGet();
            return Flux.just(response);
        });
        var definition = AgentDefinition.builder("scope", ChatClient.builder(model).build()).build();
        var factory = factory(input -> List.of());
        var agent = factory.create(definition);
        var runtime = new AgentRuntime(id -> Optional.of(definition), factory);
        java.util.function.Function<AgentRequest, Object> execute = switch (entry) {
            case "client.text" -> agent::answer;
            case "client.textStream" -> request -> agent.answerStream(request).blockLast();
            case "client.native" -> agent::chatResponse;
            case "client.nativeStream" -> request -> agent.chatResponseStream(request).blockLast();
            case "client.entity" -> request -> agent.entity(request, ScopeValue.class);
            case "runtime.text" -> runtime::answer;
            case "runtime.textStream" -> request -> runtime.answerStream(request).blockLast();
            case "runtime.native" -> runtime::chatResponse;
            case "runtime.nativeStream" -> request -> runtime.chatResponseStream(request).blockLast();
            case "runtime.entity" -> request -> runtime.entity(request, ScopeValue.class);
            default -> throw new IllegalArgumentException(entry);
        };
        try (var scope = new AgentExecutionScope(Duration.ofSeconds(5), AgentExecutionLimits.DEFAULT, 1)) {
            var request = AgentRequest.builder("question").agentId("scope").executionScope(scope).build();
            assertThat(execute.apply(request)).isNotNull();
            assertThatThrownBy(() -> execute.apply(request)).hasMessageContaining("scope round budget exhausted");
            assertThat(calls).hasValue(1);
        }
    }

    record ScopeValue(String value) {
    }

    @Test
    void continuousStreamDoesNotRefreshTheScopeDeadline() throws Exception {
        var stopped = new CountDownLatch(1);
        var model = TestChatModels.create();
        when(model.stream(any(Prompt.class))).thenReturn(Flux.interval(Duration.ofMillis(20))
            .map(i -> new ChatResponse(List.of(new Generation(new AssistantMessage("tick")))))
            .doOnCancel(stopped::countDown));
        var agent = factory(input -> List.of())
            .create(AgentDefinition.builder("scope", ChatClient.builder(model).build()).build());
        try (var scope = new AgentExecutionScope(Duration.ofMillis(180), AgentExecutionLimits.DEFAULT, 1)) {
            assertThatThrownBy(
                    () -> agent.chatResponseStream(AgentRequest.builder("ticks").executionScope(scope).build())
                        .blockLast(Duration.ofSeconds(2)))
                .hasStackTraceContaining("TimeoutException");
            assertThat(stopped.await(1, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void runRejectsCompletionWhenContinuationDecisionCrossesScopeDeadline() throws Exception {
        try (var scope = new AgentExecutionScope(Duration.ofMillis(100), AgentExecutionLimits.DEFAULT, 1)) {
            assertThatThrownBy(() -> scope.run(round -> AgentRequest.of("round"), request -> "done",
                    new BoundedExecutionLoop.Continuation<String>() {
                        public boolean shouldContinue(int round, String value) {
                            try {
                                Thread.sleep(150);
                            }
                            catch (InterruptedException error) {
                                Thread.currentThread().interrupt();
                            }
                            return false;
                        }

                        public void prepareNext(int round, String value) {
                            fail("unexpected continuation");
                        }
                    }))
                .hasStackTraceContaining("scope deadline exceeded");
        }
    }

    @Test
    void runRejectsNextRoundWhenPreparationCrossesScopeDeadline() throws Exception {
        try (var scope = new AgentExecutionScope(Duration.ofMillis(100), AgentExecutionLimits.DEFAULT, 2)) {
            assertThatThrownBy(() -> scope.run(round -> AgentRequest.of("round"), request -> "done",
                    new BoundedExecutionLoop.Continuation<String>() {
                        public boolean shouldContinue(int round, String value) {
                            return true;
                        }

                        public void prepareNext(int round, String value) {
                            try {
                                Thread.sleep(150);
                            }
                            catch (InterruptedException error) {
                                Thread.currentThread().interrupt();
                            }
                        }
                    }))
                .hasStackTraceContaining("scope deadline exceeded");
        }
    }

    @Test
    void continuationSharesToolBudgetAndNeverStartsAnotherToolAfterExhaustion() {
        var agent = agent(true);
        try (var scope = new AgentExecutionScope(Duration.ofSeconds(5), new AgentExecutionLimits(2, 1, 2), 4)) {
            assertThatThrownBy(() -> scope.run(round -> AgentRequest.of("round " + round), agent::answer,
                    new BoundedExecutionLoop.Continuation<AgentClient.Answer>() {
                        public boolean shouldContinue(int round, AgentClient.Answer answer) {
                            return true;
                        }

                        public void prepareNext(int round, AgentClient.Answer answer) {
                        }
                    }))
                .hasStackTraceContaining("scope tool budget exhausted");
            assertThat(calls).hasValue(2);
        }
        assertThat(agent.answer(AgentRequest.of("independent")).answer()).isEqualTo("ok");
        assertThat(calls).hasValue(3);
    }

    @Test
    void scopeLimitsTotalRoundsAndRepeatedSubscriptionsConsumeNewRounds() {
        var agent = agent(false);
        try (var scope = new AgentExecutionScope(Duration.ofSeconds(5), AgentExecutionLimits.DEFAULT, 2)) {
            var request = AgentRequest.builder("question")
                .executionScope(scope)
                .toolContextFactory(() -> Map.of("private", new Object()))
                .build();
            var flux = agent.answerStream(request);
            flux.blockLast(Duration.ofSeconds(2));
            flux.blockLast(Duration.ofSeconds(2));
            assertThatThrownBy(() -> flux.blockLast(Duration.ofSeconds(2)))
                .hasMessageContaining("scope round budget exhausted");
            assertThat(calls).hasValue(2);
        }
    }

    @Test
    void scopeRunStopsAtItsRoundLimitWithoutPreparingAnExtraRound() {
        var prepared = new AtomicInteger();
        try (var scope = new AgentExecutionScope(Duration.ofSeconds(5), AgentExecutionLimits.DEFAULT, 2)) {
            var result = scope.run(round -> AgentRequest.of("round"), agent(false)::answer,
                    new BoundedExecutionLoop.Continuation<AgentClient.Answer>() {
                        public boolean shouldContinue(int round, AgentClient.Answer value) {
                            return true;
                        }

                        public void prepareNext(int round, AgentClient.Answer value) {
                            prepared.incrementAndGet();
                        }
                    });
            assertThat(result)
                .isEqualTo(new BoundedExecutionLoop.Result(2, BoundedExecutionLoop.StopReason.LIMIT_REACHED));
            assertThat(prepared).hasValue(1);
        }
    }

    @Test
    void deadlineIncludesTheGapBetweenRoundsAndRegistryLookup() throws Exception {
        try (var scope = new AgentExecutionScope(Duration.ofMillis(180), AgentExecutionLimits.DEFAULT, 3)) {
            var request = AgentRequest.builder("question").agentId("slow").executionScope(scope).build();
            var model = TestChatModels.create();
            var definition = AgentDefinition.builder("slow", ChatClient.builder(model).build()).build();
            AgentRegistry registry = id -> {
                try {
                    Thread.sleep(1000);
                }
                catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                }
                return Optional.of(definition);
            };
            var runtime = new AgentRuntime(registry, factory(input -> List.of()));
            assertThatThrownBy(() -> runtime.chatResponse(request)).hasStackTraceContaining("TimeoutException");
            verify(model, never()).call(any(Prompt.class));
        }
        try (var scope = new AgentExecutionScope(Duration.ofMillis(180), AgentExecutionLimits.DEFAULT, 3)) {
            agent(false).answer(AgentRequest.builder("first").executionScope(scope).build());
            Thread.sleep(220);
            assertThat(scope.remaining()).isEqualTo(Duration.ZERO);
            assertThatThrownBy(scope::ensureActive).hasStackTraceContaining("TimeoutException");
            assertThatThrownBy(() -> agent(false).answer(AgentRequest.builder("second").executionScope(scope).build()))
                .hasStackTraceContaining("TimeoutException");
        }
    }

    @Test
    void closeCancelsActiveExecutionAndScopeRejectsConcurrentRootWriters() throws Exception {
        var started = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        var model = TestChatModels.create();
        when(model.stream(any(Prompt.class))).thenReturn(
                Flux.<ChatResponse>never().doOnSubscribe(s -> started.countDown()).doOnCancel(stopped::countDown));
        var agent = factory(input -> List.of())
            .create(AgentDefinition.builder("scope", ChatClient.builder(model).build()).build());
        var scope = new AgentExecutionScope(Duration.ofSeconds(5), AgentExecutionLimits.DEFAULT, 3);
        var errors = new CopyOnWriteArrayList<Throwable>();
        var subscription = agent.answerStream(AgentRequest.builder("first").executionScope(scope).build())
            .subscribe(v -> {
            }, errors::add);
        try {
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> agent.answer(AgentRequest.builder("concurrent").executionScope(scope).build()))
                .hasMessageContaining("scope already has an active root");
            assertThatThrownBy(
                    () -> agent.answer(AgentRequest.builder("still concurrent").executionScope(scope).build()))
                .hasMessageContaining("scope already has an active root");
            scope.close();
            scope.close();
            assertThat(stopped.await(2, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> agent.answer(AgentRequest.builder("closed").executionScope(scope).build()))
                .isInstanceOf(CancellationException.class);
        }
        finally {
            scope.close();
            subscription.dispose();
        }
    }

    @Test
    void validatesScopeBoundaryAndRunCannotReplaceAnotherScope() {
        assertThatThrownBy(() -> new AgentExecutionScope(Duration.ZERO, AgentExecutionLimits.DEFAULT, 1))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AgentExecutionScope(Duration.ofSeconds(-1), AgentExecutionLimits.DEFAULT, 1))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AgentExecutionScope(Duration.ofSeconds(1), AgentExecutionLimits.DEFAULT, 0))
            .isInstanceOf(IllegalArgumentException.class);
        try (var scope = new AgentExecutionScope(Duration.ofSeconds(5), AgentExecutionLimits.DEFAULT, 2);
                var other = new AgentExecutionScope(Duration.ofSeconds(5), AgentExecutionLimits.DEFAULT, 1)) {
            assertThatThrownBy(() -> scope.run(round -> AgentRequest.builder("question").executionScope(other).build(),
                    agent(false)::answer, new BoundedExecutionLoop.Continuation<AgentClient.Answer>() {
                        public boolean shouldContinue(int round, AgentClient.Answer value) {
                            return false;
                        }

                        public void prepareNext(int round, AgentClient.Answer value) {
                            fail("unexpected continuation");
                        }
                    }))
                .hasMessageContaining("another execution scope");
            scope.close();
            var result = scope.run(round -> {
                throw new AssertionError("closed scope must not execute");
            }, request -> "unexpected", new BoundedExecutionLoop.Continuation<String>() {
                public boolean shouldContinue(int round, String value) {
                    return true;
                }

                public void prepareNext(int round, String value) {
                    fail("unexpected continuation");
                }
            });
            assertThat(result).isEqualTo(new BoundedExecutionLoop.Result(0, BoundedExecutionLoop.StopReason.CANCELLED));
        }
    }

    private AgentClient agent(boolean tools) {
        ToolCallback tool = new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("lookup").description("lookup").inputSchema("{}").build();
            }

            public String call(String input) {
                calls.incrementAndGet();
                return "found";
            }
        };
        var model = TestChatModels.create();
        java.util.function.Function<Prompt, ChatResponse> respond = prompt -> {
            if (tools) {
                var options = (ToolCallingChatOptions) prompt.getOptions();
                options.getToolCallbacks().getFirst().call("{}", new ToolContext(options.getToolContext()));
            }
            else
                calls.incrementAndGet();
            return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
        };
        when(model.call(any(Prompt.class))).thenAnswer(call -> respond.apply(call.getArgument(0)));
        when(model.stream(any(Prompt.class))).thenAnswer(call -> Flux.just(respond.apply(call.getArgument(0))));
        AgentToolResolver resolver = input -> tools ? List.of(tool) : List.of();
        return factory(resolver)
            .create(AgentDefinition.builder("scope", ChatClient.builder(model).build()).toolResolver(resolver).build());
    }

    private AgentClientFactory factory(AgentToolResolver resolver) {
        return new AgentClientFactory(
                new AgentRequestExecutor(resolver, new ObjectMapper(), properties, ObservationRegistry.NOOP),
                properties);
    }

}
