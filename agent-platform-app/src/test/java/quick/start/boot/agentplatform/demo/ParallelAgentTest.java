package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.core.*;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.definition.ToolDefinition;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ParallelAgentTest {

    private final List<AgentExecutionEvent> events = new CopyOnWriteArrayList<>();

    private final Map<String, Function<AgentClientFactory, AgentClient>> specs = new LinkedHashMap<>();

    private final AtomicReference<List<AgentChildResult>> results = new AtomicReference<>();

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void childrenKeepTheirParentObservationAcrossWorkerThreads(boolean parallel) {
        var observations = ObservationRegistry.create();
        var completed = new CopyOnWriteArrayList<Observation.Context>();
        observations.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
            public boolean supportsContext(Observation.Context context) {
                return true;
            }

            public void onStop(Observation.Context context) {
                completed.add(context);
            }
        });
        worker("worker", prompt -> prompt.getUserMessage().getText());
        var runtime = runtime(context -> parallel
                ? context.callAgents(List.of(request("one", "worker"), request("two", "worker")), 2,
                        AgentChildFailureMode.COLLECT)
                : List.of(new AgentChildResult.Success(0, "worker", context.callAgent(request("one", "worker"))),
                        new AgentChildResult.Success(1, "worker", context.callAgent(request("two", "worker")))),
                AgentExecutionLimits.DEFAULT, observations, "worker");
        var business = Observation.start("business.request", observations);
        try (var scope = business.openScope()) {
            runtime.chatResponse(AgentRequest.builder("root").agentId("root").build());
        }
        finally {
            business.stop();
        }
        var executions = completed.stream().filter(context -> context.getName().equals("agent.execution")).toList();
        assertThat(executions).hasSize(3);
        var root = executions.getLast();
        assertThat(root.getParentObservation()).isSameAs(business);
        assertThat(executions.subList(0, 2)).allSatisfy(child -> {
            assertThat(child.getParentObservation()).isNotNull();
            assertThat(child.getParentObservation().getContextView()).isSameAs(root);
        });
    }

    @Test
    void completedLaterChildFreesItsSlotWhileFirstChildIsStillRunning() {
        var firstStarted = new CountDownLatch(1);
        var thirdStarted = new CountDownLatch(1);
        var filledFreeSlot = new AtomicBoolean();
        worker("worker", prompt -> {
            String message = prompt.getUserMessage().getText();
            try {
                if (message.equals("first")) {
                    firstStarted.countDown();
                    filledFreeSlot.set(thirdStarted.await(2, TimeUnit.SECONDS));
                }
                else if (message.equals("second")) {
                    assertThat(firstStarted.await(2, TimeUnit.SECONDS)).isTrue();
                }
                else {
                    thirdStarted.countDown();
                }
                return message;
            }
            catch (InterruptedException error) {
                throw new RuntimeException(error);
            }
        });
        run(context -> context.callAgents(
                List.of(request("first", "worker"), request("second", "worker"), request("third", "worker")), 2,
                AgentChildFailureMode.COLLECT), AgentExecutionLimits.DEFAULT, "worker");
        assertThat(filledFreeSlot).as("the third child starts before the first child finishes").isTrue();
        assertThat(results.get()).extracting(AgentChildResult::index).containsExactly(0, 1, 2);
        assertThat(results.get()).allSatisfy(result -> assertThat(result).isInstanceOf(AgentChildResult.Success.class));
    }

    @Test
    void boundsConcurrencyPreservesInputOrderAndIsolatesChildContexts() {
        var active = new AtomicInteger();
        var peak = new AtomicInteger();
        var entered = new CountDownLatch(2);
        var contexts = new CopyOnWriteArrayList<Object>();
        worker("worker", prompt -> {
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            entered.countDown();
            try {
                assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
                if (prompt.getUserMessage().getText().equals("first"))
                    Thread.sleep(100);
                contexts.add(((ToolCallingChatOptions) prompt.getOptions()).getToolContext().get("private"));
                return prompt.getUserMessage().getText();
            }
            catch (InterruptedException error) {
                throw new RuntimeException(error);
            }
            finally {
                active.decrementAndGet();
            }
        });
        var requests = List.of(request("first", "worker"), request("second", "worker"), request("third", "worker"));
        run(context -> context.callAgents(requests, 2, AgentChildFailureMode.COLLECT), AgentExecutionLimits.DEFAULT,
                "worker");
        assertThat(peak).hasValue(2);
        assertThat(results.get()).hasSize(3)
            .allSatisfy(result -> assertThat(result).isInstanceOf(AgentChildResult.Success.class));
        assertThat(results.get()
            .stream()
            .map(result -> ((AgentChildResult.Success) result).response()
                .chatResponse()
                .getResult()
                .getOutput()
                .getText()))
            .containsExactly("first", "second", "third");
        assertThat(contexts).hasSize(3).doesNotHaveDuplicates();
        var starts = events.stream().filter(AgentExecutionEvent.Started.class::isInstance).toList();
        assertThat(starts).hasSize(4);
        var root = starts.getFirst().context().executionId();
        assertThat(starts.subList(1, 4)).allSatisfy(event -> {
            assertThat(event.context().parentExecutionId()).isEqualTo(root);
            assertThat(event.context().rootExecutionId()).isEqualTo(root);
        });
    }

    @Test
    void collectKeepsIndividualFailuresAndSharedBudgetCannotBeExceeded() {
        var calls = new AtomicInteger();
        worker("worker", prompt -> {
            calls.incrementAndGet();
            return "ok";
        });
        run(context -> context.callAgents(
                List.of(request("one", "worker"), request("two", "worker"), request("three", "worker")), 2,
                AgentChildFailureMode.COLLECT), new AgentExecutionLimits(10, 1, 2), "worker");
        assertThat(calls).hasValue(1);
        assertThat(results.get().stream().filter(AgentChildResult.Success.class::isInstance)).hasSize(1);
        assertThat(results.get().stream().filter(AgentChildResult.Failure.class::isInstance)).hasSize(2);
        assertThat(results.get()).extracting(AgentChildResult::index).containsExactly(0, 1, 2);
    }

    @Test
    void rejectsUnselectedTargetsBeforeStartingAnyChild() {
        var calls = new AtomicInteger();
        worker("worker", prompt -> {
            calls.incrementAndGet();
            return "ok";
        });
        assertThatThrownBy(
                () -> run(context -> context.callAgents(List.of(request("one", "worker"), request("bad", "forbidden")),
                        2, AgentChildFailureMode.COLLECT), AgentExecutionLimits.DEFAULT, "worker"))
            .hasStackTraceContaining("delegation target not selected");
        assertThat(calls).hasValue(0);
    }

    @Test
    void failFastCancelsRunningSiblingAndDoesNotStartQueuedChildren() throws Exception {
        var entered = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var queued = new AtomicInteger();
        worker("slow", prompt -> {
            entered.countDown();
            try {
                Thread.sleep(10000);
                return "late";
            }
            catch (InterruptedException error) {
                interrupted.countDown();
                throw new RuntimeException(error);
            }
        });
        worker("fail", prompt -> {
            try {
                assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            }
            catch (InterruptedException error) {
                throw new RuntimeException(error);
            }
            throw new IllegalStateException("child failed");
        });
        worker("queued", prompt -> {
            queued.incrementAndGet();
            return "unexpected";
        });
        assertThatThrownBy(
                () -> run(
                        context -> context.callAgents(
                                List.of(request("slow", "slow"), request("fail", "fail"), request("queued", "queued")),
                                2, AgentChildFailureMode.FAIL_FAST),
                        AgentExecutionLimits.DEFAULT, "slow", "fail", "queued"))
            .hasStackTraceContaining("child failed");
        assertThat(interrupted.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(queued).hasValue(0);
    }

    @Test
    void collectRetainsWorkerFailureAndContinuesQueuedWork() {
        worker("worker", prompt -> {
            if (prompt.getUserMessage().getText().equals("bad"))
                throw new IllegalArgumentException("invalid work");
            return prompt.getUserMessage().getText();
        });
        run(context -> context.callAgents(
                List.of(request("first", "worker"), request("bad", "worker"), request("last", "worker")), 1,
                AgentChildFailureMode.COLLECT), AgentExecutionLimits.DEFAULT, "worker");
        assertThat(results.get()).hasSize(3);
        assertThat(results.get().get(0)).isInstanceOf(AgentChildResult.Success.class);
        assertThat(results.get().get(1)).isInstanceOfSatisfying(AgentChildResult.Failure.class,
                failure -> assertThat(failure.error()).hasStackTraceContaining("invalid work"));
        assertThat(results.get().get(2)).isInstanceOfSatisfying(AgentChildResult.Success.class,
                success -> assertThat(success.response().chatResponse().getResult().getOutput().getText())
                    .isEqualTo("last"));
    }

    @Test
    void emptyBatchAndInvalidConcurrencyDoNotStartChildren() {
        var runtime = runtime(context -> {
            assertThat(context.callAgents(List.of(), 1, AgentChildFailureMode.COLLECT)).isEmpty();
            assertThatThrownBy(() -> context.callAgents(List.of(), 0, AgentChildFailureMode.COLLECT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxConcurrency");
            return List.of();
        }, AgentExecutionLimits.DEFAULT);
        runtime.chatResponse(AgentRequest.builder("question").agentId("root").build());
        assertThat(events.stream().filter(AgentExecutionEvent.Started.class::isInstance)).hasSize(1);
    }

    @Test
    void scopeSharesChildBudgetAcrossRounds() {
        var calls = new AtomicInteger();
        worker("worker", prompt -> {
            calls.incrementAndGet();
            return "ok";
        });
        var runtime = runtime(context -> context.callAgents(List.of(request("one", "worker"), request("two", "worker")),
                2, AgentChildFailureMode.COLLECT), AgentExecutionLimits.DEFAULT, "worker");
        try (var scope = new AgentExecutionScope(Duration.ofSeconds(5), new AgentExecutionLimits(10, 3, 1), 3)) {
            var root = AgentRequest.builder("question").agentId("root").executionScope(scope).build();
            runtime.chatResponse(root);
            assertThat(calls).hasValue(2);
            runtime.chatResponse(root);
            assertThat(calls).hasValue(3);
            assertThat(results.get().stream().filter(AgentChildResult.Failure.class::isInstance)).hasSize(1);
        }
    }

    @Test
    void childCannotReplaceScope() {
        try (var scope = new AgentExecutionScope(Duration.ofSeconds(5), AgentExecutionLimits.DEFAULT, 1);
                var other = new AgentExecutionScope(Duration.ofSeconds(5), AgentExecutionLimits.DEFAULT, 1)) {
            var replacing = runtime(context -> context.callAgents(
                    List.of(AgentRequest.builder("child").agentId("worker").executionScope(other).build()), 1,
                    AgentChildFailureMode.COLLECT), AgentExecutionLimits.DEFAULT, "worker");
            assertThatThrownBy(() -> replacing
                .chatResponse(AgentRequest.builder("root").agentId("root").executionScope(scope).build()))
                .hasStackTraceContaining("child cannot replace execution scope");
            assertThat(events.stream().filter(AgentExecutionEvent.Started.class::isInstance)).hasSize(1);
        }
    }

    @Test
    void descendantsShareScopeToolBudgetAcrossRounds() {
        var tools = new AtomicInteger();
        org.springframework.ai.tool.ToolCallback tool = new org.springframework.ai.tool.ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("lookup").description("lookup").inputSchema("{}").build();
            }

            public String call(String input) {
                tools.incrementAndGet();
                return "found";
            }
        };
        worker("worker", prompt -> {
            var options = (ToolCallingChatOptions) prompt.getOptions();
            return AgentRequestContext.fromContext(options.getToolContext()).wrap(tool).call("{}");
        });
        try (var scope = new AgentExecutionScope(Duration.ofSeconds(5), new AgentExecutionLimits(2, 4, 1), 2)) {
            var runtime = runtime(
                    context -> context
                        .callAgents(List.of(AgentRequest.builder("one").agentId("worker").executionScope(scope).build(),
                                request("two", "worker")), 2, AgentChildFailureMode.COLLECT),
                    AgentExecutionLimits.DEFAULT, "worker");
            var root = AgentRequest.builder("root").agentId("root").executionScope(scope).build();
            runtime.chatResponse(root);
            assertThat(tools).hasValue(2);
            assertThat(results.get())
                .allSatisfy(result -> assertThat(result).isInstanceOf(AgentChildResult.Success.class));
            runtime.chatResponse(root);
            assertThat(tools).hasValue(2);
            assertThat(results.get())
                .allSatisfy(result -> assertThat(result).isInstanceOfSatisfying(AgentChildResult.Failure.class,
                        failure -> assertThat(failure.error()).hasStackTraceContaining("scope tool budget exhausted")));
        }
    }

    @Test
    void scopeDepthPreventsGrandchildEvenWhenLocalLimitsAllowIt() {
        var calls = new AtomicInteger();
        worker("worker", prompt -> {
            calls.incrementAndGet();
            return "unexpected";
        });
        var nested = TestChatModels.create();
        when(nested.call(any(Prompt.class))).thenAnswer(call -> {
            var options = (ToolCallingChatOptions) ((Prompt) call.getArgument(0)).getOptions();
            return AgentRequestContext.fromContext(options.getToolContext())
                .callAgent(request("grandchild", "worker"))
                .chatResponse();
        });
        specs.put("nested",
                factory -> factory.builder("nested", ChatClient.builder(nested))
                    .toolResolver(request -> List.of(marker("worker")))
                    .build());
        var runtime = runtime(
                context -> context.callAgents(List.of(request("nested", "nested")), 1, AgentChildFailureMode.COLLECT),
                AgentExecutionLimits.DEFAULT, "nested");
        try (var scope = new AgentExecutionScope(Duration.ofSeconds(5), new AgentExecutionLimits(10, 5, 1), 1)) {
            runtime.chatResponse(AgentRequest.builder("root").agentId("root").executionScope(scope).build());
            assertThat(calls).hasValue(0);
            assertThat(results.get()).singleElement()
                .isInstanceOfSatisfying(AgentChildResult.Failure.class, failure -> assertThat(failure.error())
                    .hasStackTraceContaining("scope delegation depth exhausted"));
        }
    }

    @Test
    void closingScopeCancelsRunningBatchEvenInCollectMode() throws Exception {
        var entered = new CountDownLatch(2);
        var stopped = new CountDownLatch(2);
        var queued = new AtomicInteger();
        worker("slow", prompt -> {
            entered.countDown();
            try {
                Thread.sleep(10000);
                return "late";
            }
            catch (InterruptedException error) {
                stopped.countDown();
                throw new RuntimeException(error);
            }
        });
        worker("queued", prompt -> {
            queued.incrementAndGet();
            return "unexpected";
        });
        var runtime = runtime(context -> context.callAgents(
                List.of(request("one", "slow"), request("two", "slow"), request("third", "queued")), 2,
                AgentChildFailureMode.COLLECT), AgentExecutionLimits.DEFAULT, "slow", "queued");
        try (var scope = new AgentExecutionScope(Duration.ofSeconds(5), AgentExecutionLimits.DEFAULT, 1)) {
            var future = CompletableFuture.runAsync(() -> runtime
                .chatResponse(AgentRequest.builder("root").agentId("root").executionScope(scope).build()));
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            scope.close();
            assertThatThrownBy(() -> future.get(3, TimeUnit.SECONDS)).hasStackTraceContaining("CancellationException");
            assertThat(stopped.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(queued).hasValue(0);
        }
    }

    private void run(Function<AgentRequestContext, List<AgentChildResult>> operation, AgentExecutionLimits limits,
            String... targets) {
        runtime(operation, limits, targets).chatResponse(AgentRequest.builder("question").agentId("root").build());
    }

    private AgentRuntime runtime(Function<AgentRequestContext, List<AgentChildResult>> operation,
            AgentExecutionLimits limits, String... targets) {
        return runtime(operation, limits, ObservationRegistry.NOOP, targets);
    }

    private AgentRuntime runtime(Function<AgentRequestContext, List<AgentChildResult>> operation,
            AgentExecutionLimits limits, ObservationRegistry observations, String... targets) {
        var model = TestChatModels.create();
        when(model.call(any(Prompt.class))).thenAnswer(call -> {
            var options = (ToolCallingChatOptions) ((Prompt) call.getArgument(0)).getOptions();
            results.set(operation.apply(AgentRequestContext.fromContext(options.getToolContext())));
            return response("done");
        });
        var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(input -> List.of(), new ObjectMapper(), properties, observations,
                events::add, limits);
        var factory = new AgentClientFactory(executor, properties);
        var registry = new InMemoryAgentRegistry();
        specs.values().forEach(spec -> registry.register(spec.apply(factory)));
        var tools = Arrays.stream(targets).map(this::marker).toList();
        registry.register(factory.builder("root", ChatClient.builder(model))
            .toolResolver(input -> new ArrayList<>(tools))
            .build());
        return new AgentRuntime(registry, properties);
    }

    private AgentDelegationTool marker(String target) {
        return new AgentDelegationTool() {
            public String targetAgentId() {
                return target;
            }

            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder()
                    .name("delegate_" + target)
                    .description(target)
                    .inputSchema("{}")
                    .build();
            }

            public String call(String input) {
                throw new UnsupportedOperationException();
            }
        };
    }

    private void worker(String id, Function<Prompt, String> operation) {
        var model = TestChatModels.create();
        when(model.call(any(Prompt.class))).thenAnswer(call -> response(operation.apply(call.getArgument(0))));
        specs.put(id, factory -> factory.builder(id, ChatClient.builder(model)).build());
    }

    private AgentRequest request(String message, String id) {
        return AgentRequest.builder(message)
            .agentId(id)
            .toolContextFactory(() -> Map.of("private", new Object()))
            .build();
    }

    private ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

}
