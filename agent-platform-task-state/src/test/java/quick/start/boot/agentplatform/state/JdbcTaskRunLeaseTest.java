package quick.start.boot.agentplatform.state;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

class JdbcTaskRunLeaseTest {

    private static final TaskKey KEY = new TaskKey("tenant", "alice", "leased-run");

    private static final Instant NOW = Instant.parse("2026-12-11T00:00:00Z");

    @Test
    void onlyLeaseHolderCanCommitAndExpiryFencesEvenBeforeRecovery() {
        var store = open("lease-fencing", NOW);
        var created = store.create(KEY, "draft", "created");
        var running = store.claim(KEY, command(created, TaskRunStatus.RUNNING, null, "started"), "node-a",
                Duration.ofSeconds(30));

        assertThat(running.lease().owner()).isEqualTo("node-a");
        assertThat(running.lease().expiresAt()).isEqualTo(NOW.plusSeconds(30));
        assertThatThrownBy(() -> store.transition(KEY,
                new TaskRunCommand<>(running.version(), TaskRunStatus.COMPLETED, "done", null,
                        List.of(new TaskRunEventData("unfenced", "COMPLETED", "")), null)))
            .isInstanceOf(OptimisticLockingFailureException.class);
        var expired = open("lease-fencing", NOW.plusSeconds(30));
        assertThatThrownBy(() -> expired.transition(KEY, command(running, TaskRunStatus.COMPLETED, null, "done")))
            .isInstanceOf(OptimisticLockingFailureException.class);
        assertThat(store.transition(KEY, command(running, TaskRunStatus.COMPLETED, null, "done")).lease()).isNull();
    }

    @Test
    void renewKeepsTokenAndVersionAndCannotResurrectAnExpiredLease() {
        var store = open("lease-renew", NOW);
        var created = store.create(KEY, "draft", "created");
        var running = store.claim(KEY, command(created, TaskRunStatus.RUNNING, null, "started"), "node-a",
                Duration.ofSeconds(30));
        var later = open("lease-renew", NOW.plusSeconds(10));
        var renewed = later.renew(KEY, running.lease().token(), Duration.ofSeconds(30));
        assertThat(renewed.token()).isEqualTo(running.lease().token());
        assertThat(renewed.expiresAt()).isEqualTo(NOW.plusSeconds(40));
        assertThat(later.load(KEY).version()).isEqualTo(running.version());
        var continued = later.transition(KEY, command(running, TaskRunStatus.RUNNING, null, "continued"));
        assertThat(continued.lease().expiresAt()).isEqualTo(renewed.expiresAt());
        assertThatThrownBy(() -> open("lease-renew", NOW.plusSeconds(40)).renew(KEY, running.lease().token(),
                Duration.ofSeconds(30)))
            .isInstanceOf(OptimisticLockingFailureException.class);
    }

    @Test
    void duplicateClaimNeverGrantsASecondExecutionAndMissingTokenCannotRecover() {
        var store = open("lease-claim-once", NOW);
        var created = store.create(KEY, "draft", "created");
        var claim = command(created, TaskRunStatus.RUNNING, null, "started");
        var running = store.claim(KEY, claim, "node-a", Duration.ofSeconds(30));
        assertThatThrownBy(() -> store.claim(KEY, claim, "node-b", Duration.ofSeconds(30)))
            .isInstanceOf(OptimisticLockingFailureException.class);
        assertThat(store.eventsAfter(KEY, 0, 10)).hasSize(2);
        var expired = open("lease-claim-once", NOW.plusSeconds(31));
        assertThatThrownBy(() -> expired.recover(KEY,
                new TaskRunCommand<>(running.version(), TaskRunStatus.FAILED, "failed", null,
                        List.of(new TaskRunEventData("unguarded", "FAILED", "")), null)))
            .isInstanceOf(OptimisticLockingFailureException.class);
    }

    @Test
    void concurrentRecoveryDecisionsHaveOneWinner() throws Exception {
        var store = open("lease-recovery-race", NOW);
        var created = store.create(KEY, "draft", "created");
        var running = store.claim(KEY, command(created, TaskRunStatus.RUNNING, null, "started"), "node-a",
                Duration.ofSeconds(30));
        var expired = open("lease-recovery-race", NOW.plusSeconds(31));
        var ready = new java.util.concurrent.CountDownLatch(2);
        var go = new java.util.concurrent.CountDownLatch(1);
        try (var workers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = List.of("recover-a", "recover-b").stream().map(id -> workers.submit(() -> {
                ready.countDown();
                if (!go.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    throw new AssertionError("recovery start timeout");
                try {
                    expired.recover(KEY, command(running, TaskRunStatus.FAILED, null, id));
                    return true;
                }
                catch (OptimisticLockingFailureException conflict) {
                    return false;
                }
            })).toList();
            try {
                assertThat(ready.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            }
            finally {
                go.countDown();
            }
            assertThat(List.of(futures.getFirst().get(5, java.util.concurrent.TimeUnit.SECONDS),
                    futures.getLast().get(5, java.util.concurrent.TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(true, false);
        }
        assertThat(expired.eventsAfter(KEY, running.eventCursor(), 10)).hasSize(1);
    }

    @Test
    void discoversOnlyOwnersExpiredRunsAndRecoversOnceWithoutCallingAgent() {
        var store = open("lease-recovery", NOW);
        var created = store.create(KEY, "draft", "created");
        var running = store.claim(KEY, command(created, TaskRunStatus.RUNNING, null, "started"), "node-a",
                Duration.ofSeconds(30));
        assertThat(store.expiredRuns("tenant", "alice", 10)).isEmpty();
        var later = open("lease-recovery", NOW.plusSeconds(31));
        assertThat(later.expiredRuns("tenant", "bob", 10)).isEmpty();
        var expired = later.expiredRuns("tenant", "alice", 10).getFirst();
        assertThat(expired.key()).isEqualTo(KEY);
        assertThatThrownBy(() -> store.recover(KEY, command(running, TaskRunStatus.FAILED, null, "premature")))
            .isInstanceOf(OptimisticLockingFailureException.class);
        var pending = TaskRunInteraction.input("verify", "请核对上一次处理结果");
        var waiting = later.recover(KEY,
                command(expired.snapshot(), TaskRunStatus.WAITING_FOR_INPUT, pending, "recovered"));
        assertThat(waiting.lease()).isNull();
        assertThat(waiting.pendingInteraction()).isEqualTo(pending);
        assertThat(later.expiredRuns("tenant", "alice", 10)).isEmpty();
        assertThatThrownBy(
                () -> later.recover(KEY, command(expired.snapshot(), TaskRunStatus.FAILED, null, "other-recovery")))
            .isInstanceOf(OptimisticLockingFailureException.class);
        assertThatThrownBy(
                () -> store.transition(KEY, command(running, TaskRunStatus.COMPLETED, null, "late-complete")))
            .isInstanceOf(OptimisticLockingFailureException.class);
    }

    private static TaskRunCommand<String> command(TaskRunSnapshot<String> snapshot, TaskRunStatus status,
            TaskRunInteraction pending, String eventId) {
        return new TaskRunCommand<>(snapshot.version(), status, snapshot.state(), pending,
                List.of(new TaskRunEventData(eventId, "RUN_UPDATED", "")),
                snapshot.lease() == null ? null : snapshot.lease().token());
    }

    private static JdbcTaskRunStore<String> open(String name, Instant now) {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("task-state-schema.sql")).execute(source);
        return new JdbcTaskRunStore<>(new JdbcTemplate(source), new ObjectMapper(), String.class,
                Clock.fixed(now, ZoneOffset.UTC));
    }

}
