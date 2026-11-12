package quick.start.boot.agentplatform.state.operation;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.dao.OptimisticLockingFailureException;
import quick.start.boot.agentplatform.state.*;
import static org.assertj.core.api.Assertions.*;

class TaskOperationExecutorTest {

    @TempDir
    Path directory;
    static final Clock NOW = Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), ZoneOffset.UTC);
    static final Duration LIFETIME = Duration.ofMinutes(5);
    static final TaskKey KEY = new TaskKey("tenant", "user", "transfer");

    public record Transfer(String recipient, BigDecimal totalCny) {
    }

    public record TransferTask(BigDecimal budget, TaskOperation<Transfer> operation) {
    }

    static final Transfer PLAN = new Transfer("recipient-1", new BigDecimal("10.00"));

    @Test
    void frameworkConfirmsPersistsAndExecutesAnIndependentDomain() {
        var store = store();
        var calls = new AtomicInteger();
        var executor = executor(store, gateway(calls), NOW);
        var initial = proposed(store);
        assertThatThrownBy(() -> executor.execute(KEY, initial.version())).isInstanceOf(IllegalArgumentException.class);
        var confirmed = executor.confirm(KEY, initial.version());
        assertThat(confirmed.state().operation().approval().confirmedVersion()).isEqualTo(confirmed.version());
        assertThat(confirmed.state().operation().approval().expiresAt()).isEqualTo(NOW.instant().plus(LIFETIME));
        var done = executor.execute(KEY, confirmed.version());
        assertThat(done.state().operation().phase()).isEqualTo(TaskOperation.Phase.SUCCEEDED);
        assertThat(done.state().operation().execution().resultId()).isEqualTo("transfer-receipt");
        assertThat(done.state().budget()).isEqualByComparingTo("20");
        assertThat(calls).hasValue(1);
        assertThat(executor.reconcile(KEY)).isEqualTo(done);
    }

    @Test
    void anyTaskRevisionChangeInvalidatesConfirmationEvenWhenApprovalIsCopied() {
        var store = store();
        var calls = new AtomicInteger();
        var executor = executor(store, gateway(calls), NOW);
        var confirmed = executor.confirm(KEY, proposed(store).version());
        var changed = store.save(KEY, new StateUpdate<>(confirmed.version(),
                new TransferTask(new BigDecimal("30"), confirmed.state().operation())));
        assertThatThrownBy(() -> executor.execute(KEY, confirmed.version()))
            .isInstanceOf(OptimisticLockingFailureException.class);
        assertThatThrownBy(() -> executor.execute(KEY, changed.version())).hasMessageContaining("approval");
        assertThat(calls).hasValue(0);
    }

    @Test
    void approvalExpiresAtExactBoundaryAndCannotBeRenewedByTheModel() {
        var store = store();
        var calls = new AtomicInteger();
        var executor = executor(store, gateway(calls), NOW);
        var confirmed = executor.confirm(KEY, proposed(store).version());
        assertThatThrownBy(() -> executor.confirm(KEY, confirmed.version()))
            .isInstanceOf(IllegalArgumentException.class);
        var expired = executor(store, gateway(calls), Clock.offset(NOW, LIFETIME));
        assertThatThrownBy(() -> expired.execute(KEY, confirmed.version())).hasMessageContaining("expired");
        assertThat(calls).hasValue(0);
    }

    @Test
    void businessValidationRunsAgainImmediatelyBeforeExecution() {
        var store = store();
        var calls = new AtomicInteger();
        var validation = new AtomicInteger();
        var adapter = TaskOperationAdapter.of(TransferTask::operation,
                (state, operation) -> new TransferTask(state.budget(), operation), (state, proposal) -> {
                    if (validation.incrementAndGet() > 1)
                        throw new SecurityException("permission revoked");
                });
        var executor = new TaskOperationExecutor<>(
                new TaskOperationExecutor.Dependencies<>(store, adapter, gateway(calls), NOW, LIFETIME));
        var confirmed = executor.confirm(KEY, proposed(store).version());
        assertThatThrownBy(() -> executor.execute(KEY, confirmed.version())).isInstanceOf(SecurityException.class);
        assertThat(calls).hasValue(0);
        assertThat(store.load(KEY).state().operation().phase()).isEqualTo(TaskOperation.Phase.CONFIRMED);
    }

    @Test
    void concurrentRequestsOnlyClaimOneExecution() throws Exception {
        var store = store();
        var calls = new AtomicInteger();
        var executor = executor(store, gateway(calls), NOW);
        var confirmed = executor.confirm(KEY, proposed(store).version());
        try (var pool = Executors.newFixedThreadPool(6)) {
            var jobs = java.util.stream.IntStream.range(0, 6).mapToObj(i -> pool.submit(() -> {
                try {
                    executor.execute(KEY, confirmed.version());
                    return true;
                }
                catch (OptimisticLockingFailureException | IllegalArgumentException conflict) {
                    return false;
                }
            })).toList();
            int successes = 0;
            for (var job : jobs)
                if (job.get())
                    successes++;
            assertThat(successes).isEqualTo(1);
        }
        assertThat(calls).hasValue(1);
    }

    @Test
    void lostResponseIsQueriedAfterRestartWithoutRepeatingExecute() {
        var store = store();
        var calls = new AtomicInteger();
        var gateway = OperationGateway.<Transfer>of(command -> {
            calls.incrementAndGet();
            throw new IllegalStateException("lost response");
        }, key -> new OperationReceipt(OperationReceipt.Status.SUCCEEDED, "transfer-receipt"));
        var executor = executor(store, gateway, NOW);
        var unknown = executor.execute(KEY, executor.confirm(KEY, proposed(store).version()).version());
        assertThat(unknown.state().operation().phase()).isEqualTo(TaskOperation.Phase.UNCERTAIN);
        assertThatThrownBy(() -> executor.execute(KEY, unknown.version())).isInstanceOf(IllegalArgumentException.class);
        var recovered = executor(store(), gateway, NOW).reconcile(KEY);
        assertThat(recovered.state().operation().execution().operationKey())
            .isEqualTo(unknown.state().operation().execution().operationKey());
        assertThat(recovered.state().operation().phase()).isEqualTo(TaskOperation.Phase.SUCCEEDED);
        assertThat(calls).hasValue(1);
    }

    @Test
    void localCommitFailureLeavesSubmittingAndCanBeReconciled() {
        var store = store();
        var calls = new AtomicInteger();
        var failing = new TaskStateStore<TransferTask>() {
            public TaskSnapshot<TransferTask> create(TaskKey k, TransferTask s) {
                return store.create(k, s);
            }

            public TaskSnapshot<TransferTask> load(TaskKey k) {
                return store.load(k);
            }

            public TaskSnapshot<TransferTask> save(TaskKey k, StateUpdate<TransferTask> u) {
                if (u.state().operation().phase() == TaskOperation.Phase.SUCCEEDED)
                    throw new IllegalStateException("local commit failed");
                return store.save(k, u);
            }
        };
        var executor = executor(failing, gateway(calls), NOW);
        var confirmed = executor.confirm(KEY, proposed(store).version());
        assertThatThrownBy(() -> executor.execute(KEY, confirmed.version())).hasMessage("local commit failed");
        assertThat(store.load(KEY).state().operation().phase()).isEqualTo(TaskOperation.Phase.SUBMITTING);
        assertThat(executor(store(), gateway(calls), NOW).reconcile(KEY).state().operation().phase())
            .isEqualTo(TaskOperation.Phase.SUCCEEDED);
        assertThat(calls).hasValue(1);
    }

    @Test
    void absentPendingAndRejectedRemainDistinctAndDoNotTriggerRetries() {
        for (var status : List.of(OperationReceipt.Status.ABSENT, OperationReceipt.Status.PENDING,
                OperationReceipt.Status.REJECTED)) {
            var key = new TaskKey("tenant", "user", status.name());
            var store = store();
            var calls = new AtomicInteger();
            var gateway = OperationGateway.<Transfer>of(command -> {
                calls.incrementAndGet();
                return new OperationReceipt(status, null);
            }, id -> new OperationReceipt(status, null));
            var executor = executor(store, gateway, NOW);
            var initial = store.create(key, new TransferTask(new BigDecimal("20"), TaskOperation.proposed(PLAN)));
            var done = executor.execute(key, executor.confirm(key, initial.version()).version());
            var expected = status == OperationReceipt.Status.REJECTED ? TaskOperation.Phase.REJECTED
                    : TaskOperation.Phase.UNCERTAIN;
            assertThat(done.state().operation().phase()).isEqualTo(expected);
            assertThat(executor.reconcile(key).state().operation().phase()).isEqualTo(expected);
            assertThat(calls).hasValue(1);
        }
    }

    private TaskSnapshot<TransferTask> proposed(TaskStateStore<TransferTask> store) {
        return store.create(KEY, new TransferTask(new BigDecimal("20"), TaskOperation.proposed(PLAN)));
    }

    private TaskOperationExecutor<TransferTask, Transfer> executor(TaskStateStore<TransferTask> store,
            OperationGateway<Transfer> gateway, Clock clock) {
        var adapter = TaskOperationAdapter.<TransferTask, Transfer>of(TransferTask::operation,
                (state, operation) -> new TransferTask(state.budget(), operation), (state, proposal) -> {
                    if (proposal.totalCny().compareTo(state.budget()) > 0)
                        throw new IllegalArgumentException("budget exceeded");
                });
        return new TaskOperationExecutor<>(
                new TaskOperationExecutor.Dependencies<>(store, adapter, gateway, clock, LIFETIME));
    }

    private OperationGateway<Transfer> gateway(AtomicInteger calls) {
        return OperationGateway.<Transfer>of(command -> {
            assertThat(store().load(command.task()).state().operation().phase())
                .isEqualTo(TaskOperation.Phase.SUBMITTING);
            calls.incrementAndGet();
            return new OperationReceipt(OperationReceipt.Status.SUCCEEDED, "transfer-receipt");
        }, key -> new OperationReceipt(OperationReceipt.Status.SUCCEEDED, "transfer-receipt"));
    }

    private TaskStateStore<TransferTask> store() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:file:" + directory.resolve("transfers").toAbsolutePath());
        new ResourceDatabasePopulator(new ClassPathResource("task-state-schema.sql")).execute(source);
        return new JdbcTaskStateStore<>(new JdbcTemplate(source), new ObjectMapper().findAndRegisterModules(),
                TransferTask.class);
    }

}
