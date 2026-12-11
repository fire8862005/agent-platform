package quick.start.boot.agentplatform.state;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import static org.assertj.core.api.Assertions.*;

class JdbcTaskRunStoreTest {

    private final TaskKey key = new TaskKey("tenant-a", "alice", "order-1");

    @Test
    void singleEventUsesTheSameBatchDigestFormatAsMultipleEvents() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:uniform-digest;DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("task-state-schema.sql")).execute(source);
        var jdbc = new JdbcTemplate(source);
        var json = new ObjectMapper();
        var store = new JdbcTaskRunStore<>(jdbc, json, Order.class);
        var created = store.create(key, new Order("draft", null), "created");
        var state = new Order("working", null);
        var event = new TaskRunEventData("started", "RUN_STARTED", "");
        var command = new TaskRunCommand<>(created.version(), TaskRunStatus.RUNNING, state, null, List.of(event), null);

        store.transition(key, command);

        var expected = quick.start.boot.agentplatform.core.StructuredDigests.sha256Hex(Long.toString(created.version()),
                TaskRunStatus.RUNNING.name(), json.writeValueAsString(state), "", "", "", "", event.eventId(),
                event.eventType(), event.payload());
        assertThat(jdbc.queryForObject("SELECT request_digest FROM AGENT_TASK_RUN_EVENT WHERE event_id = 'started'",
                String.class))
            .isEqualTo(expected);
    }

    @Test
    void commitsMultipleOrderedEventsWithOneStateVersionAndReplaysTheBatchExactlyOnce() {
        var store = open("event-batch");
        var created = store.create(key, new Order("draft", null), "created-1");
        var command = new TaskRunCommand<>(created.version(), TaskRunStatus.RUNNING, new Order("planning", "Osaka"),
                null, List.of(new TaskRunEventData("state-changed", "TASK_STATE_UPDATED", "4"),
                        new TaskRunEventData("input-requested", "INPUT_REQUESTED", "interaction-1")),
                null);

        var committed = store.transition(key, command);

        assertThat(committed.version()).isEqualTo(created.version() + 1);
        assertThat(committed.eventCursor()).isEqualTo(created.eventCursor() + 2);
        assertThat(committed.state()).isEqualTo(new Order("planning", "Osaka"));
        assertThat(store.eventsAfter(key, created.eventCursor(), 10))
            .extracting(TaskRunEvent::cursor, TaskRunEvent::eventId, TaskRunEvent::eventType,
                    TaskRunEvent::resultingVersion)
            .containsExactly(tuple(2L, "state-changed", "TASK_STATE_UPDATED", committed.version()),
                    tuple(3L, "input-requested", "INPUT_REQUESTED", committed.version()));
        assertThat(store.transition(key, command)).isEqualTo(committed);
        assertThat(store.eventsAfter(key, created.eventCursor(), 10)).hasSize(2);
    }

    @Test
    void rejectsBatchWhenAnyEventIdWasPreviouslyUsedWithoutChangingTheRun() {
        var store = open("partial-event-replay");
        var created = store.create(key, new Order("draft", null), "created-1");
        var running = store.transition(key, command(created, TaskRunStatus.RUNNING, new Order("working", null), null,
                "already-used", "TASK_STARTED", ""));
        var partialReplay = new TaskRunCommand<>(running.version(), TaskRunStatus.WAITING_FOR_INPUT,
                new Order("waiting", null), TaskRunInteraction.input("next", "Continue?"),
                List.of(new TaskRunEventData("new-event", "STATE_RECORDED", "state"),
                        new TaskRunEventData("already-used", "INPUT_REQUESTED", "next")),
                null);

        assertThatThrownBy(() -> store.transition(key, partialReplay)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("eventId");

        assertThat(store.load(key)).isEqualTo(running);
        assertThat(store.eventsAfter(key, 0, 10)).hasSize(2);
    }

    @Test
    void batchReplayDigestIncludesEveryOrderedEvent() {
        var store = open("batch-digest");
        var created = store.create(key, new Order("draft", null), "created-1");
        var command = new TaskRunCommand<>(created.version(), TaskRunStatus.RUNNING, new Order("planning", "Osaka"),
                null, List.of(new TaskRunEventData("state-changed", "TASK_STATE_UPDATED", "4"),
                        new TaskRunEventData("input-requested", "INPUT_REQUESTED", "interaction-1")),
                null);
        store.transition(key, command);
        var changedBatch = new TaskRunCommand<>(created.version(), TaskRunStatus.RUNNING,
                new Order("planning", "Osaka"), null,
                List.of(new TaskRunEventData("state-changed", "TASK_STATE_UPDATED", "4"),
                        new TaskRunEventData("input-requested", "INPUT_REQUESTED", "interaction-2")),
                null);

        assertThatThrownBy(() -> store.transition(key, changedBatch)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("different task update");
    }

    @Test
    void rollsBackStateCursorAndFirstEventWhenTheSecondBatchInsertViolatesACheckConstraint() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:batch-insert-rollback;DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("task-state-schema.sql")).execute(source);
        var jdbc = new JdbcTemplate(source);
        var store = new JdbcTaskRunStore<>(jdbc, new ObjectMapper(), Order.class);
        var created = store.create(key, new Order("draft", null), "created-1");
        var originalEvents = store.eventsAfter(key, 0, 10);
        var command = new TaskRunCommand<>(created.version(), TaskRunStatus.WAITING_FOR_INPUT,
                new Order("waiting", "Osaka"), TaskRunInteraction.input("destination", "Confirm Osaka?"),
                List.of(new TaskRunEventData("state-changed", "TASK_STATE_UPDATED", "4"),
                        new TaskRunEventData("input-requested", "INPUT_REQUESTED", "destination")),
                null);
        jdbc.execute("""
                ALTER TABLE AGENT_TASK_RUN_EVENT ADD CONSTRAINT REJECT_SECOND_BATCH_EVENT
                CHECK (event_type <> 'INPUT_REQUESTED')
                """);

        assertThatThrownBy(() -> store.transition(key, command)).isInstanceOf(DataIntegrityViolationException.class)
            .rootCause()
            .isInstanceOf(java.sql.SQLException.class)
            .hasMessageContaining("REJECT_SECOND_BATCH_EVENT");

        assertThat(store.load(key)).isEqualTo(created);
        assertThat(store.load(key).eventCursor()).isEqualTo(created.eventCursor());
        assertThat(store.eventsAfter(key, 0, 10)).containsExactlyElementsOf(originalEvents);
        assertThat(store.eventsAfter(key, created.eventCursor(), 10)).isEmpty();

        // 解除故障后可用同一命令重试，证明首事件的幂等标识和游标也已回滚。
        jdbc.execute("ALTER TABLE AGENT_TASK_RUN_EVENT DROP CONSTRAINT REJECT_SECOND_BATCH_EVENT");
        var committed = store.transition(key, command);
        assertThat(committed.version()).isEqualTo(created.version() + 1);
        assertThat(committed.eventCursor()).isEqualTo(created.eventCursor() + 2);
        assertThat(committed.status()).isEqualTo(command.status());
        assertThat(committed.state()).isEqualTo(command.state());
        assertThat(committed.pendingInteraction()).isEqualTo(command.pendingInteraction());
        assertThat(store.eventsAfter(key, created.eventCursor(), 10))
            .extracting(TaskRunEvent::cursor, TaskRunEvent::eventId, TaskRunEvent::resultingVersion)
            .containsExactly(tuple(2L, "state-changed", committed.version()),
                    tuple(3L, "input-requested", committed.version()));
    }

    @Test
    void rejectsReorderedOrReducedBatchReplaysWithoutChangingTheCommittedRunOrEvents() {
        var store = open("batch-shape-replay");
        var created = store.create(key, new Order("draft", null), "created-1");
        var first = new TaskRunEventData("state-changed", "TASK_STATE_UPDATED", "4");
        var second = new TaskRunEventData("input-requested", "INPUT_REQUESTED", "interaction-1");
        var third = new TaskRunEventData("audit-recorded", "DECISION_AUDITED", "waiting");
        var command = new TaskRunCommand<>(created.version(), TaskRunStatus.WAITING_FOR_INPUT,
                new Order("waiting", "Osaka"), TaskRunInteraction.input("interaction-1", "Continue?"),
                List.of(first, second, third), null);
        var committed = store.transition(key, command);
        var committedEvents = store.eventsAfter(key, 0, 10);

        for (var alteredEvents : List.of(List.of(first, third, second), List.of(second, first, third),
                List.of(first, second), List.of(first, third), List.of(second, third), List.of(first))) {
            var altered = new TaskRunCommand<>(command.expectedVersion(), command.status(), command.state(),
                    command.pendingInteraction(), alteredEvents, null);

            assertThatThrownBy(() -> store.transition(key, altered)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("different task update");
            assertThat(store.load(key)).isEqualTo(committed);
            assertThat(store.eventsAfter(key, 0, 10)).containsExactlyElementsOf(committedEvents);
        }

        assertThat(store.transition(key, command)).isEqualTo(committed);
        assertThat(store.eventsAfter(key, 0, 10)).containsExactlyElementsOf(committedEvents);
    }

    @Test
    void concurrentRetriesOfTheSameBatchCommitOneVersionAndOneCopyOfEveryOrderedEvent() throws Exception {
        var first = open("duplicate-batch");
        var second = open("duplicate-batch");
        var created = first.create(key, new Order("draft", null), "created-1");
        var command = new TaskRunCommand<>(created.version(), TaskRunStatus.WAITING_FOR_INPUT,
                new Order("waiting", "Osaka"), TaskRunInteraction.input("destination", "Confirm Osaka?"),
                List.of(new TaskRunEventData("state-changed", "TASK_STATE_UPDATED", "4"),
                        new TaskRunEventData("input-requested", "INPUT_REQUESTED", "destination")),
                null);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = List.of(first, second).stream().map(store -> workers.submit(() -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS))
                    throw new AssertionError("test timeout");
                return store.transition(key, command);
            })).toList();
            try {
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            }
            finally {
                start.countDown();
            }
            assertThat(futures.getFirst().get(5, TimeUnit.SECONDS))
                .isEqualTo(futures.getLast().get(5, TimeUnit.SECONDS));
        }

        var committed = first.load(key);
        assertThat(second.load(key)).isEqualTo(committed);
        assertThat(committed.version()).isEqualTo(created.version() + 1);
        assertThat(committed.eventCursor()).isEqualTo(created.eventCursor() + 2);
        assertThat(committed.status()).isEqualTo(command.status());
        assertThat(committed.state()).isEqualTo(command.state());
        assertThat(committed.pendingInteraction()).isEqualTo(command.pendingInteraction());
        assertThat(first.eventsAfter(key, 0, 10))
            .extracting(TaskRunEvent::cursor, TaskRunEvent::eventId, TaskRunEvent::resultingVersion)
            .containsExactly(tuple(1L, "created-1", created.version()), tuple(2L, "state-changed", committed.version()),
                    tuple(3L, "input-requested", committed.version()));
        assertThat(second.transition(key, command)).isEqualTo(committed);
        assertThat(first.eventsAfter(key, 0, 10)).hasSize(3);
    }

    @Test
    void parksAndResumesTaskAfterStoreRestartWithReplayableEvents() {
        var first = open("restart");
        var created = first.create(key, new Order("draft", null), "created-1");
        var running = first.transition(key, command(created, TaskRunStatus.RUNNING, new Order("collecting", null), null,
                "started-1", "TASK_STARTED", ""));
        var waiting = first.transition(key, command(running, TaskRunStatus.WAITING_FOR_INPUT, running.state(),
                TaskRunInteraction.input("destination", "请提供目的地"), "question-1", "INPUT_REQUESTED", "请提供目的地"));

        var restarted = open("restart");
        assertThat(restarted.load(key)).isEqualTo(waiting);
        assertThat(restarted.create(key, new Order("must-not-overwrite", null), "duplicate-create")).isEqualTo(waiting);
        assertThat(restarted.eventsAfter(key, created.eventCursor(), 10))
            .extracting(TaskRunEvent::cursor, TaskRunEvent::eventType)
            .containsExactly(tuple(2L, "TASK_STARTED"), tuple(3L, "INPUT_REQUESTED"));

        var answer = command(waiting, TaskRunStatus.RUNNING, new Order("planning", "Osaka"), null, "answer-1",
                "USER_INPUT_RECEIVED", "Osaka");
        var resumed = restarted.transition(key, answer);
        assertThat(restarted.transition(key, answer)).isEqualTo(resumed);
        assertThat(restarted.eventsAfter(key, waiting.eventCursor(), 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("USER_INPUT_RECEIVED");
        assertThat(resumed.state().destination()).isEqualTo("Osaka");
    }

    @Test
    void rejectsInvalidTransitionsStaleWritersAndReusedEventIds() {
        var store = open("boundaries");
        var created = store.create(key, new Order("draft", null), "created-1");

        assertThatThrownBy(() -> command(created, TaskRunStatus.RUNNING, created.state(), null, "bad-event-type",
                "task started", ""))
            .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> store.transition(key,
                command(created, TaskRunStatus.COMPLETED, created.state(), null, "finished-1", "TASK_COMPLETED", "")))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.transition(key,
                command(created, TaskRunStatus.WAITING_FOR_APPROVAL, created.state(),
                        TaskRunInteraction.input("confirm", "确认订单？"), "approval-1", "APPROVAL_REQUESTED", "")))
            .isInstanceOf(IllegalArgumentException.class);

        var running = store.transition(key, command(created, TaskRunStatus.RUNNING, new Order("collecting", null), null,
                "started-1", "TASK_STARTED", ""));
        assertThatThrownBy(() -> store.transition(key,
                command(created, TaskRunStatus.RUNNING, new Order("other", null), null, "stale-1", "TASK_STARTED", "")))
            .isInstanceOf(OptimisticLockingFailureException.class);
        assertThatThrownBy(() -> store.transition(key, command(running, TaskRunStatus.RUNNING, running.state(), null,
                "started-1", "TASK_STARTED", "different")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void scopesTasksAndEventCursorsToAuthenticatedOwner() {
        var store = open("identity");
        var created = store.create(key, new Order("draft", null), "created-1");
        var running = store.transition(key, command(created, TaskRunStatus.RUNNING, new Order("collecting", null), null,
                "started-1", "TASK_STARTED", ""));

        for (var other : List.of(new TaskKey("tenant-b", "alice", "order-1"), new TaskKey("tenant-a", "bob", "order-1"),
                new TaskKey("tenant-a", "alice", "order-2"))) {
            assertThatThrownBy(() -> store.load(other)).isInstanceOf(EmptyResultDataAccessException.class);
            assertThatThrownBy(() -> store.eventsAfter(other, 0, 10))
                .isInstanceOf(EmptyResultDataAccessException.class);
        }
        assertThat(running.eventCursor()).isEqualTo(2);
    }

    @Test
    void persistsApprovalAndAllowsApplicationToResumeAndComplete() {
        var store = open("approval");
        var created = store.create(key, new Order("draft", null), "created-1");
        var waiting = store.transition(key, command(created, TaskRunStatus.WAITING_FOR_APPROVAL, created.state(),
                TaskRunInteraction.approval("submit-order", "确认提交订单？"), "approval-1", "APPROVAL_REQUESTED", "确认提交订单？"));

        var restarted = open("approval");
        assertThat(restarted.load(key).pendingInteraction())
            .isEqualTo(TaskRunInteraction.approval("submit-order", "确认提交订单？"));
        var resumed = restarted.transition(key, command(waiting, TaskRunStatus.RUNNING, new Order("submitting", null),
                null, "approved-1", "APPROVAL_RECEIVED", "approved"));
        var completed = restarted.transition(key, command(resumed, TaskRunStatus.COMPLETED,
                new Order("submitted", null), null, "complete-1", "TASK_COMPLETED", ""));

        assertThat(restarted.load(key)).isEqualTo(completed);
        assertThat(restarted.eventsAfter(key, 1, 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("APPROVAL_REQUESTED", "APPROVAL_RECEIVED", "TASK_COMPLETED");
        assertThatThrownBy(() -> restarted.transition(key,
                command(completed, TaskRunStatus.RUNNING, completed.state(), null, "late-1", "TASK_REOPENED", "")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void competingInputConsumersOnlyGrantOneClaim() throws Exception {
        var first = new TaskRunLifecycle<>(open("input-race"));
        var second = new TaskRunLifecycle<>(open("input-race"));
        var created = first.create(key, new Order("draft", null), "created");
        var waiting = first.transition(key, created, TaskRunStatus.WAITING_FOR_INPUT, created.state(),
                TaskRunInteraction.input("destination", "Where to?"),
                List.of(new TaskRunEventData("question", "INPUT_REQUESTED", "")));
        var bothObserved = new CountDownLatch(2);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var claims = List.of(first, second).stream().map(lifecycle -> workers.submit(() -> {
                try {
                    lifecycle.resumeInput(key, "destination", observed -> {
                        bothObserved.countDown();
                        await(bothObserved);
                        return new Order("planning", "Osaka");
                    }, "INPUT_RECEIVED", "destination");
                    return true;
                }
                catch (TaskRunLifecycle.StaleInteractionException stale) {
                    return false;
                }
            })).toList();
            assertThat(List.of(claims.getFirst().get(10, TimeUnit.SECONDS), claims.getLast().get(10, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(true, false);
        }
        assertThat(first.load(key).status()).isEqualTo(TaskRunStatus.RUNNING);
        assertThat(first.eventsAfter(key, waiting.eventCursor(), 10)).extracting(TaskRunEvent::eventType)
            .containsExactly("INPUT_RECEIVED");
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS))
                throw new AssertionError("both submissions must observe the pending input");
        }
        catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
    }

    @Test
    void concurrentWritersCannotCommitTheSameTaskVersion() throws Exception {
        var first = open("concurrent");
        var second = open("concurrent");
        var created = first.create(key, new Order("draft", null), "created-1");
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = List.of(first, second).stream().map(store -> workers.submit(() -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS))
                    throw new AssertionError("test timeout");
                try {
                    store.transition(key, command(created, TaskRunStatus.RUNNING, new Order("working", null), null,
                            "running-" + Thread.currentThread().threadId(), "TASK_STARTED", ""));
                    return true;
                }
                catch (OptimisticLockingFailureException expected) {
                    return false;
                }
            })).toList();
            try {
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            }
            finally {
                start.countDown();
            }
            assertThat(List.of(futures.get(0).get(5, TimeUnit.SECONDS), futures.get(1).get(5, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(true, false);
        }
        var finalState = first.load(key);
        assertThat(finalState.version()).isEqualTo(1);
        assertThat(finalState.eventCursor()).isEqualTo(2);
        assertThat(first.eventsAfter(key, 0, 10)).hasSize(2);
    }

    @Test
    void concurrentRetriesWithTheSameEventIdCommitExactlyOnce() throws Exception {
        var first = open("duplicate-event");
        var second = open("duplicate-event");
        var created = first.create(key, new Order("draft", null), "created-1");
        var command = command(created, TaskRunStatus.RUNNING, new Order("working", null), null, "running-1",
                "TASK_STARTED", "");
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = List.of(first, second).stream().map(store -> workers.submit(() -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS))
                    throw new AssertionError("test timeout");
                return store.transition(key, command);
            })).toList();
            try {
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            }
            finally {
                start.countDown();
            }
            assertThat(futures.get(0).get(5, TimeUnit.SECONDS)).isEqualTo(futures.get(1).get(5, TimeUnit.SECONDS));
        }
        assertThat(first.load(key).version()).isEqualTo(1);
        assertThat(first.eventsAfter(key, 0, 10)).hasSize(2);
    }

    private JdbcTaskRunStore<Order> open(String name) {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("task-state-schema.sql")).execute(source);
        return new JdbcTaskRunStore<>(new JdbcTemplate(source), new ObjectMapper(), Order.class);
    }

    private static TaskRunCommand<Order> command(TaskRunSnapshot<Order> current, TaskRunStatus status, Order state,
            TaskRunInteraction interaction, String eventId, String eventType, String eventPayload) {
        return new TaskRunCommand<>(current.version(), status, state, interaction,
                List.of(new TaskRunEventData(eventId, eventType, eventPayload)), null);
    }

    public record Order(String phase, String destination) {
    }

}
