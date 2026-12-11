package quick.start.boot.agentplatform.state;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentContentFormat;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TaskRunStreamSupportTest {

    private static final TaskKey KEY = new TaskKey("tenant", "subject", "task");

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = { "before-start", "duplicate-start", "blank-start", "premature-interaction", "missing-complete" })
    void invalidAgentProtocolCannotPersistOrPublishSuccess(String scenario) {
        var store = open("invalid-protocol-" + scenario);
        store.create(KEY, new State("INTAKE"), "created");
        var start = new AgentStreamEvent.Start("execution-1");
        Flux<AgentStreamEvent> source = switch (scenario) {
            case "before-start" ->
                Flux.just(new AgentStreamEvent.Delta("execution-1", "text", AgentContentFormat.PLAIN_TEXT));
            case "duplicate-start" -> Flux.just(start, start);
            case "blank-start" -> Flux.just(new AgentStreamEvent.Start(" "));
            case "premature-interaction" -> Flux.just(start, new AgentStreamEvent.InteractionRequested("execution-1",
                    "input", "CLARIFICATION", "prompt", AgentContentFormat.PLAIN_TEXT));
            case "missing-complete" -> Flux.just(start);
            default -> throw new AssertionError(scenario);
        };
        var seen = new ArrayList<AgentStreamEvent>();
        var stream = new TaskRunStreamSupport<>(store, "node-a", Duration.ofSeconds(30)).stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                observed -> new TaskRunStreamSupport.ManagedExecution(source, Mono.empty()), (observed, answer) -> {
                    throw new AssertionError("invalid protocol cannot complete");
                }, (claimed, current, termination) -> null);

        assertThatThrownBy(() -> stream.doOnNext(seen::add).blockLast()).isInstanceOf(IllegalStateException.class);
        assertThat(seen).noneMatch(event -> event instanceof AgentStreamEvent.Complete
                || event instanceof AgentStreamEvent.InteractionRequested);
        assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
        assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("TASK_CREATED", "RUN_STARTED");
    }

    @Test
    void persistsNormalCompletionBeforePublishingCompleteAndInteractionRequested() {
        var store = open("normal-completion");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store, "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30));

        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> new TaskRunStreamSupport.ManagedExecution(agentEvents(), Mono.empty()),
                (observed, answer) -> update("parked", TaskRunStatus.WAITING_FOR_INPUT, observed.state(),
                        TaskRunInteraction.input("materials", "请补充材料"), "INPUT_REQUESTED"),
                (claimed, current, termination) -> null);

        var events = stream.doOnNext(event -> {
            if (event instanceof AgentStreamEvent.Complete || event instanceof AgentStreamEvent.InteractionRequested) {
                assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.WAITING_FOR_INPUT);
                assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
                    .containsExactly("TASK_CREATED", "RUN_STARTED", "INPUT_REQUESTED");
            }
        }).collectList().block();
        assertThat(events).containsExactly(new AgentStreamEvent.Start("execution-1"),
                new AgentStreamEvent.Delta("execution-1", "已完成分析。", AgentContentFormat.PLAIN_TEXT),
                new AgentStreamEvent.Complete(new AgentClient.Answer("分析完成",
                        quick.start.boot.agentplatform.springai.AnswerEvidenceStatus.NO_SOURCE, "", List.of(),
                        "execution-1")),
                new AgentStreamEvent.InteractionRequested("execution-1", "materials", "CLARIFICATION", "请补充材料",
                        AgentContentFormat.PLAIN_TEXT));

        var persisted = store.load(KEY);
        assertThat(persisted.status()).isEqualTo(TaskRunStatus.WAITING_FOR_INPUT);
        assertThat(persisted.pendingInteraction().id()).isEqualTo("materials");
        assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("TASK_CREATED", "RUN_STARTED", "INPUT_REQUESTED");
        assertThatThrownBy(() -> stream.collectList().block())
            .hasMessageContaining("cannot be subscribed more than once");
    }

    @Test
    void doesNotPersistCompletionWhenAgentFails() {
        var store = open("stream-error");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store, "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30));
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> new TaskRunStreamSupport.ManagedExecution(
                        Flux.error(new IllegalStateException("model failed")), Mono.empty()),
                (observed, answer) -> update("parked", TaskRunStatus.WAITING_FOR_INPUT, observed.state(),
                        TaskRunInteraction.input("materials", "请补充材料"), "INPUT_REQUESTED"),
                (claimed, current, termination) -> null);

        assertThatThrownBy(() -> stream.collectList().block()).hasMessageContaining("model failed");

        assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
        assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("TASK_CREATED", "RUN_STARTED");
    }

    @Test
    void exposesCompletionPersistenceFailureWithoutPublishingTerminalEvents() {
        var delegate = open("completion-storage-failure");
        delegate.create(KEY, new State("INTAKE"), "created");
        var failingStore = spy(delegate);
        org.mockito.Mockito.doAnswer(call -> {
            TaskRunCommand<State> command = call.getArgument(1);
            if (command.events().getFirst().eventType().equals("INPUT_REQUESTED"))
                throw new IllegalStateException("database unavailable");
            return call.callRealMethod();
        }).when(failingStore).transition(any(TaskKey.class), any());
        var support = new TaskRunStreamSupport<>(failingStore, "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30));
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> new TaskRunStreamSupport.ManagedExecution(agentEvents(), Mono.empty()),
                (observed, answer) -> update("parked", TaskRunStatus.WAITING_FOR_INPUT, observed.state(),
                        TaskRunInteraction.input("materials", "请补充材料"), "INPUT_REQUESTED"),
                (claimed, current, termination) -> null);
        var seen = new ArrayList<AgentStreamEvent>();

        assertThatThrownBy(() -> stream.doOnNext(seen::add).collectList().block())
            .hasMessageContaining("database unavailable");

        assertThat(seen).extracting(Object::getClass)
            .containsExactly(AgentStreamEvent.Start.class, AgentStreamEvent.Delta.class);
        assertThat(delegate.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
    }

    @Test
    void rejectsAgentEventsAfterCompleteBeforePersistingTheRunCompletion() {
        var store = open("event-after-complete");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store, "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30));
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> new TaskRunStreamSupport.ManagedExecution(
                        Flux.just(new AgentStreamEvent.Start("execution-1"),
                                new AgentStreamEvent.Complete(new AgentClient.Answer("done",
                                        quick.start.boot.agentplatform.springai.AnswerEvidenceStatus.NO_SOURCE, "",
                                        List.of(), "execution-1")),
                                new AgentStreamEvent.Delta("execution-1", "late", AgentContentFormat.PLAIN_TEXT)),
                        Mono.empty()),
                (observed, answer) -> update("parked", TaskRunStatus.WAITING_FOR_INPUT, observed.state(),
                        TaskRunInteraction.input("next", "继续"), "INPUT_REQUESTED"),
                (claimed, current, termination) -> null);

        assertThatThrownBy(() -> stream.collectList().block()).hasMessageContaining("after Complete");

        assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
        assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("TASK_CREATED", "RUN_STARTED");
    }

    @Test
    void rejectsACompletionDecisionWithAnInvalidPendingInteraction() {
        var store = open("invalid-pending-interaction");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store, "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30));
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> new TaskRunStreamSupport.ManagedExecution(agentEvents(), Mono.empty()),
                (observed, answer) -> update("invalid", TaskRunStatus.WAITING_FOR_INPUT, observed.state(), null,
                        "INPUT_REQUESTED"),
                (claimed, current, termination) -> null);

        assertThatThrownBy(() -> stream.collectList().block()).hasMessageContaining("input interaction is required");

        assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
        assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("TASK_CREATED", "RUN_STARTED");
    }

    @Test
    void rejectsAnAgentStreamWhoseExecutionIdChanges() {
        var store = open("execution-id-change");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store, "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30));
        var stream = support
            .stream(KEY, observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                    ignored -> new TaskRunStreamSupport.ManagedExecution(Flux.just(
                            new AgentStreamEvent.Start("execution-1"),
                            new AgentStreamEvent.Delta("execution-2", "mismatched", AgentContentFormat.PLAIN_TEXT),
                            new AgentStreamEvent.Complete(new AgentClient.Answer("done",
                                    quick.start.boot.agentplatform.springai.AnswerEvidenceStatus.NO_SOURCE, "",
                                    List.of(), "execution-1"))),
                            Mono.empty()),
                    (observed, answer) -> update("parked", TaskRunStatus.COMPLETED, observed.state(), null,
                            "COMPLETED"),
                    (claimed, current, termination) -> null);

        assertThatThrownBy(() -> stream.collectList().block()).hasMessageContaining("executionId changed");

        assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
        assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("TASK_CREATED", "RUN_STARTED");
    }

    @Test
    void onlyWaitingOrCompletedStatesCanFinishANormalAgentStream() {
        var store = open("invalid-completion-decision");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store, "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30));
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> new TaskRunStreamSupport.ManagedExecution(agentEvents(), Mono.empty()),
                (observed, answer) -> update("still-running", TaskRunStatus.RUNNING, observed.state(), null,
                        "RUN_STILL_RUNNING"),
                (claimed, current, termination) -> null);

        assertThatThrownBy(() -> stream.collectList().block()).hasMessageContaining("completion status");

        assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
        assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("TASK_CREATED", "RUN_STARTED");
    }

    @Test
    void rejectsASecondSubscriptionWhileTheRunIsAlreadyRunning() {
        var store = open("duplicate-subscription");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store, "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30));
        var sink = Sinks.many().unicast().<AgentStreamEvent>onBackpressureBuffer();
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> new TaskRunStreamSupport.ManagedExecution(Flux.defer(() -> {
                    sink.tryEmitNext(new AgentStreamEvent.Start("execution-1"));
                    return sink.asFlux();
                }), Mono.empty()),
                (observed, answer) -> update("parked", TaskRunStatus.WAITING_FOR_INPUT, observed.state(),
                        TaskRunInteraction.input("materials", "请补充材料"), "INPUT_REQUESTED"),
                (claimed, current, termination) -> null);
        var received = new ArrayList<AgentStreamEvent>();
        var failure = new AtomicReference<Throwable>();
        Disposable active = stream.subscribe(received::add, failure::set);
        assertThat(received).containsExactly(new AgentStreamEvent.Start("execution-1"));
        var another = support.stream(KEY,
                observed -> update("second-start", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> new TaskRunStreamSupport.ManagedExecution(agentEvents(), Mono.empty()),
                (observed, answer) -> update("second-parked", TaskRunStatus.WAITING_FOR_INPUT, observed.state(),
                        TaskRunInteraction.input("materials", "请补充材料"), "INPUT_REQUESTED"),
                (claimed, current, termination) -> null);
        assertThatThrownBy(() -> another.collectList().block()).hasMessageContaining("already running");
        sink.tryEmitNext(agentEvents().blockLast());
        sink.tryEmitComplete();
        active.dispose();
    }

    @Test
    void exposesCasFailureWithoutPublishingTerminalEvents() {
        var store = open("completion-cas");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store, "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30));
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> new TaskRunStreamSupport.ManagedExecution(agentEvents(), Mono.empty()),
                (observed, answer) -> {
                    store.transition(KEY,
                            new TaskRunCommand<>(observed.version(), TaskRunStatus.RUNNING, observed.state(), null,
                                    List.of(new TaskRunEventData("concurrent", "CONCURRENT", "")),
                                    observed.lease().token()));
                    return update("parked", TaskRunStatus.WAITING_FOR_INPUT, observed.state(),
                            TaskRunInteraction.input("materials", "请补充材料"), "INPUT_REQUESTED");
                }, (claimed, current, termination) -> null);

        var seen = new ArrayList<AgentStreamEvent>();
        assertThatThrownBy(() -> stream.doOnNext(seen::add).collectList().block())
            .isInstanceOf(OptimisticLockingFailureException.class);
        assertThat(seen).extracting(Object::getClass)
            .containsExactly(AgentStreamEvent.Start.class, AgentStreamEvent.Delta.class);
        assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
        assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("TASK_CREATED", "RUN_STARTED", "CONCURRENT");
    }

    @Test
    void managedExecutionPersistsAnEventBatchOnlyAfterToolsDrainAndBeforeTerminalDelivery() {
        var store = open("managed-batch-completion");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store, "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30));
        var drain = Sinks.<Void>empty();
        var seen = new ArrayList<AgentStreamEvent>();
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> new TaskRunStreamSupport.ManagedExecution(agentEvents(), drain.asMono()),
                (observed, answer) -> new TaskRunStreamSupport.Update<>(TaskRunStatus.WAITING_FOR_INPUT,
                        observed.state(), TaskRunInteraction.input("materials", "请补充材料"),
                        List.of(new TaskRunEventData("parked", "INPUT_REQUESTED", "materials"),
                                new TaskRunEventData("audit", "DECISION_AUDITED", "input"))),
                (claimed, current, termination) -> null);

        Disposable delivery = stream.subscribe(seen::add, error -> {
            throw new AssertionError(error);
        });
        try {
            assertThat(seen).extracting(Object::getClass)
                .containsExactly(AgentStreamEvent.Start.class, AgentStreamEvent.Delta.class);
            assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
            assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
                .containsExactly("TASK_CREATED", "RUN_STARTED");

            drain.tryEmitEmpty();
            assertThat(seen).extracting(Object::getClass)
                .containsExactly(AgentStreamEvent.Start.class, AgentStreamEvent.Delta.class,
                        AgentStreamEvent.Complete.class, AgentStreamEvent.InteractionRequested.class);
            var events = store.eventsAfter(KEY, 0, 10);
            assertThat(events).extracting(TaskRunEvent::eventType)
                .containsExactly("TASK_CREATED", "RUN_STARTED", "INPUT_REQUESTED", "DECISION_AUDITED");
            assertThat(events.get(2).resultingVersion()).isEqualTo(events.get(3).resultingVersion());
        }
        finally {
            delivery.dispose();
        }
    }

    @Test
    void managedErrorWaitsForToolsDrainThenAppliesBusinessFailureDecision() throws Exception {
        var store = open("managed-error-drain");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store, "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30));
        var drain = Sinks.<Void>empty();
        var failure = new IllegalStateException("agent failed");
        var drained = new AtomicBoolean();
        var decisions = new AtomicInteger();
        var received = new AtomicReference<Throwable>();
        var terminated = new CountDownLatch(1);
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> new TaskRunStreamSupport.ManagedExecution(Flux.<AgentStreamEvent>error(failure),
                        drain.asMono().doOnSuccess(ignoredSignal -> drained.set(true))),
                (observed, answer) -> {
                    throw new AssertionError("completion must not run after an Agent error");
                }, (observed, current, termination) -> {
                    assertThat(termination.kind()).isEqualTo(TaskRunStreamSupport.TerminationKind.ERROR);
                    assertThat(termination.error()).isSameAs(failure);
                    assertThat(drained).isTrue();
                    decisions.incrementAndGet();
                    return update("failed", TaskRunStatus.FAILED, observed.state(), null, "RUN_FAILED");
                });

        var delivery = stream.subscribe(ignored -> {
            throw new AssertionError("no event is expected after an Agent error");
        }, error -> {
            received.set(error);
            terminated.countDown();
        });
        try {
            assertThat(decisions).hasValue(0);
            assertThat(received).hasNullValue();
            assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
            assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
                .containsExactly("TASK_CREATED", "RUN_STARTED");

            assertThat(drain.tryEmitEmpty()).isEqualTo(Sinks.EmitResult.OK);
            assertThat(terminated.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(received).hasValue(failure);
            assertThat(decisions).hasValue(1);
            assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.FAILED);
            assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
                .containsExactly("TASK_CREATED", "RUN_STARTED", "RUN_FAILED");
        }
        finally {
            drain.tryEmitEmpty();
            delivery.dispose();
        }
    }

    @Test
    void cleanupFailureIsSuppressedOnTheOriginalAgentError() throws Exception {
        var store = open("managed-double-failure");
        store.create(KEY, new State("INTAKE"), "created");
        var failure = new IllegalStateException("agent failed");
        var cleanupFailure = new IllegalArgumentException("termination failed");
        var received = new AtomicReference<Throwable>();
        var terminated = new CountDownLatch(1);
        var stream = new TaskRunStreamSupport<>(store, "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30))
            .stream(KEY, observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                    ignored -> new TaskRunStreamSupport.ManagedExecution(Flux.error(failure), Mono.empty()),
                    (observed, answer) -> {
                        throw new AssertionError("completion must not run after an Agent error");
                    }, (claimed, current, termination) -> {
                        assertThat(termination.error()).isSameAs(failure);
                        throw cleanupFailure;
                    });

        var delivery = stream.subscribe(ignored -> {
            throw new AssertionError("terminal events must not be published");
        }, error -> {
            received.set(error);
            terminated.countDown();
        });
        try {
            assertThat(terminated.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(received.get()).isSameAs(failure);
            assertThat(failure.getSuppressed()).containsExactly(cleanupFailure);
            assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
            assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
                .containsExactly("TASK_CREATED", "RUN_STARTED");
        }
        finally {
            delivery.dispose();
        }
    }

    @ParameterizedTest
    @EnumSource(value = TaskRunStatus.class, names = { "RUNNING", "WAITING_FOR_INPUT" })
    void cancellationDoesNotApplyTheOldDecisionAfterTheCurrentVersionChanges(TaskRunStatus concurrentStatus) {
        var store = open("cancel-new-version-" + concurrentStatus);
        store.create(KEY, new State("INTAKE"), "created");
        var drain = Sinks.<Void>empty();
        var decisions = new AtomicInteger();
        var failure = new AtomicReference<Throwable>();
        var stream = new TaskRunStreamSupport<>(store, "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30))
            .stream(KEY, observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                    ignored -> new TaskRunStreamSupport.ManagedExecution(
                            Flux.<AgentStreamEvent>just(new AgentStreamEvent.Start("execution-1"))
                                .concatWith(Flux.never()),
                            drain.asMono()),
                    (observed, answer) -> {
                        throw new AssertionError("completion must not run after cancellation");
                    }, (claimed, current, termination) -> {
                        decisions.incrementAndGet();
                        return update("old-cancelled", TaskRunStatus.CANCELLED, claimed.state(), null, "OLD_CANCELLED");
                    });
        var delivery = stream.subscribe(ignored -> {
        }, failure::set);
        // 在当前线程完成排空后的清理，避免在策略尚未执行时提前断言 no-op。
        var immediate = Schedulers.immediate();
        try (var schedulers = mockStatic(Schedulers.class, CALLS_REAL_METHODS)) {
            schedulers.when(Schedulers::boundedElastic).thenReturn(immediate);
            delivery.dispose();
            var claimed = store.load(KEY);
            var pending = concurrentStatus == TaskRunStatus.WAITING_FOR_INPUT
                    ? TaskRunInteraction.input("new-input", "new prompt") : null;
            var current = store.transition(KEY,
                    new TaskRunCommand<>(claimed.version(), concurrentStatus, new State("NEWER"), pending,
                            List.of(new TaskRunEventData("concurrent", "CONCURRENT", "")), claimed.lease().token()));
            var committedEvents = store.eventsAfter(KEY, 0, 10);
            assertThat(drain.tryEmitEmpty()).isEqualTo(Sinks.EmitResult.OK);
            assertThat(decisions).hasValue(0);
            assertThat(failure).hasNullValue();
            assertThat(store.load(KEY)).isEqualTo(current);
            assertThat(store.eventsAfter(KEY, 0, 10)).isEqualTo(committedEvents);
        }
        finally {
            drain.tryEmitEmpty();
            delivery.dispose();
        }
    }

    @Test
    void managedCancellationWaitsForToolsDrainThenAppliesBusinessCancellationDecision() throws Exception {
        var store = open("managed-cancel-drain");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store, "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30));
        var drain = Sinks.<Void>empty();
        var terminated = new CountDownLatch(1);
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> new TaskRunStreamSupport.ManagedExecution(
                        Flux.<AgentStreamEvent>just(new AgentStreamEvent.Start("execution-1"))
                            .concatWith(Flux.<AgentStreamEvent>never()),
                        drain.asMono()),
                (observed, answer) -> {
                    throw new AssertionError("completion must not run after cancellation");
                }, (observed, current, termination) -> {
                    assertThat(termination.kind()).isEqualTo(TaskRunStreamSupport.TerminationKind.CANCELLED);
                    assertThat(termination.error()).isNull();
                    terminated.countDown();
                    return update("cancelled", TaskRunStatus.CANCELLED, observed.state(), null, "RUN_CANCELLED");
                });

        Disposable delivery = stream.subscribe();
        try {
            delivery.dispose();
            assertThat(terminated.await(100, TimeUnit.MILLISECONDS)).isFalse();
            assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
            drain.tryEmitEmpty();
            assertThat(terminated.await(5, TimeUnit.SECONDS)).isTrue();
            org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.CANCELLED));
            assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
                .containsExactly("TASK_CREATED", "RUN_STARTED", "RUN_CANCELLED");
        }
        finally {
            delivery.dispose();
        }
    }

    private static Flux<AgentStreamEvent> agentEvents() {
        return Flux.just(new AgentStreamEvent.Start("execution-1"),
                new AgentStreamEvent.Delta("execution-1", "已完成分析。", AgentContentFormat.PLAIN_TEXT),
                new AgentStreamEvent.Complete(new AgentClient.Answer("分析完成",
                        quick.start.boot.agentplatform.springai.AnswerEvidenceStatus.NO_SOURCE, "", List.of(),
                        "execution-1")));
    }

    @Test
    void leasedStreamClaimsBeforeStartingAgentAndClearsLeaseWhenParked() {
        var store = open("leased-stream");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store, "node-a", Duration.ofSeconds(30));
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                observed -> {
                    assertThat(observed.lease()).isNotNull();
                    assertThat(store.load(KEY).lease().owner()).isEqualTo("node-a");
                    return new TaskRunStreamSupport.ManagedExecution(agentEvents(),
                            reactor.core.publisher.Mono.empty());
                },
                (observed, answer) -> update("parked", TaskRunStatus.WAITING_FOR_INPUT, observed.state(),
                        TaskRunInteraction.input("materials", "请补充材料"), "INPUT_REQUESTED"),
                (claimed, current, signal) -> null);
        assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.CREATED);
        assertThat(stream.collectList().block(Duration.ofSeconds(5))).hasSize(4);
        assertThat(store.load(KEY).lease()).isNull();
        assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.WAITING_FOR_INPUT);
    }

    @Test
    void activeExecutionRenewsItsLeaseWithoutAppendingEventsAndStopsRenewingAfterCompletion() {
        var store = spy(open("stream-auto-renew",
                Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), java.time.ZoneOffset.UTC)));
        store.create(KEY, new State("INTAKE"), "created");
        var lifetime = Duration.ofMillis(30);
        var tick = new AtomicReference<Runnable>();
        var worker = mock(Scheduler.Worker.class);
        var timer = renewalTimer(tick, worker);
        var immediate = Schedulers.immediate();
        var finish = Sinks.<AgentStreamEvent>one();
        var seen = new ArrayList<AgentStreamEvent>();
        var failure = new AtomicReference<Throwable>();
        var stream = new TaskRunStreamSupport<>(store, "node-a", lifetime).stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> new TaskRunStreamSupport.ManagedExecution(
                        Flux.<AgentStreamEvent>just(new AgentStreamEvent.Start("execution-1"))
                            .concatWith(finish.asMono()),
                        Mono.empty()),
                (observed, answer) -> update("parked", TaskRunStatus.WAITING_FOR_INPUT, observed.state(),
                        TaskRunInteraction.input("materials", "next prompt"), "INPUT_REQUESTED"),
                (claimed, current, termination) -> {
                    throw new AssertionError("successful renewal must keep the Agent running");
                });
        try (var schedulers = mockStatic(Schedulers.class, CALLS_REAL_METHODS)) {
            schedulers.when(Schedulers::parallel).thenReturn(timer);
            schedulers.when(Schedulers::boundedElastic).thenReturn(immediate);
            var delivery = stream.subscribe(seen::add, failure::set);
            try {
                var claimed = store.load(KEY);
                assertThat(claimed.lease().owner()).isEqualTo("node-a");
                assertThat(tick.get()).isNotNull();
                for (int index = 0; index < 3; index++)
                    tick.get().run();
                verify(store, times(3)).renew(KEY, claimed.lease().token(), lifetime);
                assertThat(failure).hasNullValue();
                assertThat(seen).containsExactly(new AgentStreamEvent.Start("execution-1"));
                assertThat(store.load(KEY)).isEqualTo(claimed);
                assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
                    .containsExactly("TASK_CREATED", "RUN_STARTED");

                assertThat(finish.tryEmitValue(agentEvents().blockLast())).isEqualTo(Sinks.EmitResult.OK);
                assertThat(seen).extracting(Object::getClass)
                    .containsExactly(AgentStreamEvent.Start.class, AgentStreamEvent.Complete.class,
                            AgentStreamEvent.InteractionRequested.class);
                assertThat(failure).hasNullValue();
                assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.WAITING_FOR_INPUT);
                assertThat(store.load(KEY).lease()).isNull();
                verify(worker, atLeastOnce()).dispose();
                tick.get().run();
                verify(store, times(3)).renew(KEY, claimed.lease().token(), lifetime);
                assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
                    .containsExactly("TASK_CREATED", "RUN_STARTED", "INPUT_REQUESTED");
            }
            finally {
                delivery.dispose();
                finish.tryEmitEmpty();
            }
        }
    }

    @Test
    void leaseRenewalFailureCancelsTheAgentBeforeCleanupAndDoesNotPublishComplete() {
        var store = spy(open("stream-renew-failure",
                Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), java.time.ZoneOffset.UTC)));
        store.create(KEY, new State("INTAKE"), "created");
        var lifetime = Duration.ofMillis(30);
        var lostLease = new OptimisticLockingFailureException("lease ownership lost");
        doThrow(lostLease).when(store).renew(eq(KEY), any(String.class), eq(lifetime));
        var tick = new AtomicReference<Runnable>();
        var worker = mock(Scheduler.Worker.class);
        var timer = renewalTimer(tick, worker);
        var immediate = Schedulers.immediate();
        var finish = Sinks.<AgentStreamEvent>one();
        var drain = Sinks.<Void>empty();
        var cancelled = new AtomicBoolean();
        var decisions = new AtomicInteger();
        var seen = new ArrayList<AgentStreamEvent>();
        var failure = new AtomicReference<Throwable>();
        var stream = new TaskRunStreamSupport<>(store, "node-a", lifetime).stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> new TaskRunStreamSupport.ManagedExecution(
                        Flux.<AgentStreamEvent>just(new AgentStreamEvent.Start("execution-1"))
                            .concatWith(finish.asMono())
                            .doOnCancel(() -> {
                                cancelled.set(true);
                                drain.tryEmitEmpty();
                            }),
                        drain.asMono()),
                (observed, answer) -> {
                    throw new AssertionError("lost lease must not complete the run");
                }, (claimed, current, termination) -> {
                    assertThat(cancelled).isTrue();
                    assertThat(termination.kind()).isEqualTo(TaskRunStreamSupport.TerminationKind.ERROR);
                    assertThat(termination.error()).isSameAs(lostLease);
                    decisions.incrementAndGet();
                    return null;
                });
        try (var schedulers = mockStatic(Schedulers.class, CALLS_REAL_METHODS)) {
            schedulers.when(Schedulers::parallel).thenReturn(timer);
            schedulers.when(Schedulers::boundedElastic).thenReturn(immediate);
            var delivery = stream.subscribe(seen::add, failure::set);
            try {
                var claimed = store.load(KEY);
                tick.get().run();
                assertThat(cancelled).isTrue();
                assertThat(decisions).hasValue(1);
                assertThat(failure.get()).isSameAs(lostLease);
                finish.tryEmitValue(agentEvents().blockLast());
                assertThat(seen).containsExactly(new AgentStreamEvent.Start("execution-1"));
                assertThat(store.load(KEY)).isEqualTo(claimed);
                assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
                    .containsExactly("TASK_CREATED", "RUN_STARTED");
                verify(store, times(1)).renew(KEY, claimed.lease().token(), lifetime);
                verify(worker, atLeastOnce()).dispose();
            }
            finally {
                delivery.dispose();
                drain.tryEmitEmpty();
                finish.tryEmitEmpty();
            }
        }
    }

    private static Scheduler renewalTimer(AtomicReference<Runnable> tick, Scheduler.Worker worker) {
        var timer = mock(Scheduler.class);
        when(timer.createWorker()).thenReturn(worker);
        when(worker.schedulePeriodically(any(Runnable.class), anyLong(), anyLong(), any(TimeUnit.class)))
            .thenAnswer(call -> {
                tick.set(call.getArgument(0));
                return (Disposable) () -> {
                };
            });
        return timer;
    }

    private static TaskRunStreamSupport.Update<State> update(String eventId, TaskRunStatus status, State state,
            TaskRunInteraction interaction, String eventType) {
        return new TaskRunStreamSupport.Update<>(status, state, interaction,
                List.of(new TaskRunEventData(eventId, eventType, "")));
    }

    private static JdbcTaskRunStore<State> open(String name) {
        return open(name, Clock.systemUTC());
    }

    private static JdbcTaskRunStore<State> open(String name, Clock clock) {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("task-state-schema.sql")).execute(source);
        return new JdbcTaskRunStore<>(new JdbcTemplate(source), new ObjectMapper(), State.class, clock);
    }

    private record State(String stage) {
    }

}
