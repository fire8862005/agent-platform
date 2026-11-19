package quick.start.boot.agentplatform.state;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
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
import reactor.core.publisher.Sinks;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaskRunStreamSupportTest {

    private static final TaskKey KEY = new TaskKey("tenant", "subject", "task");

    @Test
    void persistsNormalCompletionBeforePublishingCompleteAndInteractionRequested() {
        var store = open("normal-completion");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store);

        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> agentEvents(), (observed, answer) -> update("parked", TaskRunStatus.WAITING_FOR_INPUT,
                        observed.state(), TaskRunInteraction.input("materials", "请补充材料"), "INPUT_REQUESTED"));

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
        var support = new TaskRunStreamSupport<>(store);
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> Flux.error(new IllegalStateException("model failed")),
                (observed, answer) -> update("parked", TaskRunStatus.WAITING_FOR_INPUT, observed.state(),
                        TaskRunInteraction.input("materials", "请补充材料"), "INPUT_REQUESTED"));

        assertThatThrownBy(() -> stream.collectList().block()).hasMessageContaining("model failed");

        assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
        assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("TASK_CREATED", "RUN_STARTED");
    }

    @Test
    void exposesCompletionPersistenceFailureWithoutPublishingTerminalEvents() {
        var delegate = open("completion-storage-failure");
        delegate.create(KEY, new State("INTAKE"), "created");
        TaskRunStore<State> failingStore = new TaskRunStore<>() {
            @Override
            public TaskRunSnapshot<State> create(TaskKey key, State initialState, String eventId) {
                return delegate.create(key, initialState, eventId);
            }

            @Override
            public TaskRunSnapshot<State> load(TaskKey key) {
                return delegate.load(key);
            }

            @Override
            public TaskRunSnapshot<State> transition(TaskKey key, TaskRunCommand<State> command) {
                if (command.eventType().equals("INPUT_REQUESTED"))
                    throw new IllegalStateException("database unavailable");
                return delegate.transition(key, command);
            }

            @Override
            public List<TaskRunEvent> eventsAfter(TaskKey key, long cursor, int limit) {
                return delegate.eventsAfter(key, cursor, limit);
            }
        };
        var support = new TaskRunStreamSupport<>(failingStore);
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> agentEvents(), (observed, answer) -> update("parked", TaskRunStatus.WAITING_FOR_INPUT,
                        observed.state(), TaskRunInteraction.input("materials", "请补充材料"), "INPUT_REQUESTED"));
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
        var support = new TaskRunStreamSupport<>(store);
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> Flux.just(new AgentStreamEvent.Start("execution-1"),
                        new AgentStreamEvent.Complete(new AgentClient.Answer("done",
                                quick.start.boot.agentplatform.springai.AnswerEvidenceStatus.NO_SOURCE, "", List.of(),
                                "execution-1")),
                        new AgentStreamEvent.Delta("execution-1", "late", AgentContentFormat.PLAIN_TEXT)),
                (observed, answer) -> update("parked", TaskRunStatus.WAITING_FOR_INPUT, observed.state(),
                        TaskRunInteraction.input("next", "继续"), "INPUT_REQUESTED"));

        assertThatThrownBy(() -> stream.collectList().block()).hasMessageContaining("after Complete");

        assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
        assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("TASK_CREATED", "RUN_STARTED");
    }

    @Test
    void rejectsACompletionDecisionWithAnInvalidPendingInteraction() {
        var store = open("invalid-pending-interaction");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store);
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> agentEvents(), (observed, answer) -> update("invalid", TaskRunStatus.WAITING_FOR_INPUT,
                        observed.state(), null, "INPUT_REQUESTED"));

        assertThatThrownBy(() -> stream.collectList().block()).hasMessageContaining("input interaction is required");

        assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
        assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("TASK_CREATED", "RUN_STARTED");
    }

    @Test
    void rejectsAnAgentStreamWhoseExecutionIdChanges() {
        var store = open("execution-id-change");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store);
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> Flux.just(
                        new AgentStreamEvent.Start("execution-1"),
                        new AgentStreamEvent.Delta("execution-2", "mismatched", AgentContentFormat.PLAIN_TEXT),
                        new AgentStreamEvent.Complete(new AgentClient.Answer("done",
                                quick.start.boot.agentplatform.springai.AnswerEvidenceStatus.NO_SOURCE, "", List.of(),
                                "execution-1"))),
                (observed, answer) -> update("parked", TaskRunStatus.COMPLETED, observed.state(), null, "COMPLETED"));

        assertThatThrownBy(() -> stream.collectList().block()).hasMessageContaining("executionId changed");

        assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
        assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("TASK_CREATED", "RUN_STARTED");
    }

    @Test
    void onlyWaitingOrCompletedStatesCanFinishANormalAgentStream() {
        var store = open("invalid-completion-decision");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store);
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> agentEvents(), (observed, answer) -> update("still-running", TaskRunStatus.RUNNING,
                        observed.state(), null, "RUN_STILL_RUNNING"));

        assertThatThrownBy(() -> stream.collectList().block()).hasMessageContaining("completion status");

        assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
        assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("TASK_CREATED", "RUN_STARTED");
    }

    @Test
    void rejectsASecondSubscriptionWhileTheRunIsAlreadyRunning() {
        var store = open("duplicate-subscription");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store);
        var sink = Sinks.many().unicast().<AgentStreamEvent>onBackpressureBuffer();
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> Flux.defer(() -> {
                    sink.tryEmitNext(new AgentStreamEvent.Start("execution-1"));
                    return sink.asFlux();
                }), (observed, answer) -> update("parked", TaskRunStatus.WAITING_FOR_INPUT, observed.state(),
                        TaskRunInteraction.input("materials", "请补充材料"), "INPUT_REQUESTED"));
        var received = new ArrayList<AgentStreamEvent>();
        var failure = new AtomicReference<Throwable>();
        Disposable active = stream.subscribe(received::add, failure::set);
        assertThat(received).containsExactly(new AgentStreamEvent.Start("execution-1"));
        var another = support.stream(KEY,
                observed -> update("second-start", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> agentEvents(), (observed, answer) -> update("second-parked", TaskRunStatus.WAITING_FOR_INPUT,
                        observed.state(), TaskRunInteraction.input("materials", "请补充材料"), "INPUT_REQUESTED"));
        assertThatThrownBy(() -> another.collectList().block()).hasMessageContaining("already running");
        sink.tryEmitNext(agentEvents().blockLast());
        sink.tryEmitComplete();
        active.dispose();
    }

    @Test
    void exposesCasFailureWithoutPublishingTerminalEvents() {
        var store = open("completion-cas");
        store.create(KEY, new State("INTAKE"), "created");
        var support = new TaskRunStreamSupport<>(store);
        var stream = support.stream(KEY,
                observed -> update("started", TaskRunStatus.RUNNING, observed.state(), null, "RUN_STARTED"),
                ignored -> agentEvents(), (observed, answer) -> {
                    store.transition(KEY, new TaskRunCommand<>(observed.version(), TaskRunStatus.RUNNING,
                            observed.state(), null, "concurrent", "CONCURRENT", ""));
                    return update("parked", TaskRunStatus.WAITING_FOR_INPUT, observed.state(),
                            TaskRunInteraction.input("materials", "请补充材料"), "INPUT_REQUESTED");
                });

        var seen = new ArrayList<AgentStreamEvent>();
        assertThatThrownBy(() -> stream.doOnNext(seen::add).collectList().block())
            .isInstanceOf(OptimisticLockingFailureException.class);
        assertThat(seen).extracting(Object::getClass)
            .containsExactly(AgentStreamEvent.Start.class, AgentStreamEvent.Delta.class);
        assertThat(store.load(KEY).status()).isEqualTo(TaskRunStatus.RUNNING);
        assertThat(store.eventsAfter(KEY, 0, 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("TASK_CREATED", "RUN_STARTED", "CONCURRENT");
    }

    private static Flux<AgentStreamEvent> agentEvents() {
        return Flux.just(new AgentStreamEvent.Start("execution-1"),
                new AgentStreamEvent.Delta("execution-1", "已完成分析。", AgentContentFormat.PLAIN_TEXT),
                new AgentStreamEvent.Complete(new AgentClient.Answer("分析完成",
                        quick.start.boot.agentplatform.springai.AnswerEvidenceStatus.NO_SOURCE, "", List.of(),
                        "execution-1")));
    }

    private static TaskRunStreamSupport.Update<State> update(String eventId, TaskRunStatus status, State state,
            TaskRunInteraction interaction, String eventType) {
        return new TaskRunStreamSupport.Update<>(status, state, interaction, eventId, eventType, "");
    }

    private static JdbcTaskRunStore<State> open(String name) {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("task-state-schema.sql")).execute(source);
        return new JdbcTaskRunStore<>(new JdbcTemplate(source), new ObjectMapper(), State.class);
    }

    private record State(String stage) {
    }

}
