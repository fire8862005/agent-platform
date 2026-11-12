package quick.start.boot.agentplatform.state;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.dao.OptimisticLockingFailureException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaskStatePatchExecutorTest {

    private static final TaskKey KEY = new TaskKey("tenant", "subject", "task");

    @Test
    void appliesOnlySuppliedFieldsAndPreservesTheRest() {
        var store = new Store(new TaskSnapshot<>(0, new State("PEK", 3000, "keep")));
        var executor = executor(store);

        var result = executor.apply(KEY, new TaskStatePatch<>(0, new Patch("CAN", null)));

        assertThat(result.version()).isEqualTo(1);
        assertThat(result.state()).isEqualTo(new State("CAN", 3000, "keep"));
    }

    @Test
    void staleVersionIsRejectedBeforeApplyingThePatch() {
        var store = new Store(new TaskSnapshot<>(1, new State("PEK", 3000, "keep")));
        var applications = new AtomicInteger();
        var executor = new TaskStatePatchExecutor<State, Patch>(store, (state, patch) -> {
            applications.incrementAndGet();
            return new State(patch.destination(), state.budget(), state.taskId());
        });

        assertThatThrownBy(() -> executor.apply(KEY, new TaskStatePatch<>(0, new Patch("CAN", null))))
            .isInstanceOf(OptimisticLockingFailureException.class);

        assertThat(applications).hasValue(0);
        assertThat(store.snapshot.state()).isEqualTo(new State("PEK", 3000, "keep"));
    }

    @Test
    void ambiguousPatchIsRejectedByTheApplicationWithoutSaving() {
        var store = new Store(new TaskSnapshot<>(0, new State("PEK", 3000, "keep")));
        var executor = new TaskStatePatchExecutor<State, Patch>(store, (state, patch) -> {
            if (patch.destination() == null && patch.budget() == null)
                throw new IllegalArgumentException("clarification required");
            return new State(patch.destination() == null ? state.destination() : patch.destination(),
                    patch.budget() == null ? state.budget() : patch.budget(), state.taskId());
        });

        assertThatThrownBy(() -> executor.apply(KEY, new TaskStatePatch<>(0, new Patch(null, null))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("clarification required");

        assertThat(store.snapshot.version()).isZero();
        assertThat(store.saves).isZero();
    }

    @Test
    void concurrentWriteWinsAndPatchIsNotRetriedAfterCasConflict() {
        var store = new Store(new TaskSnapshot<>(0, new State("PEK", 3000, "keep")));
        store.conflictOnNextSave = true;
        var applications = new AtomicInteger();
        var executor = new TaskStatePatchExecutor<State, Patch>(store, (state, patch) -> {
            applications.incrementAndGet();
            return new State(patch.destination(), state.budget(), state.taskId());
        });

        assertThatThrownBy(() -> executor.apply(KEY, new TaskStatePatch<>(0, new Patch("CAN", null))))
            .isInstanceOf(OptimisticLockingFailureException.class);

        assertThat(applications).hasValue(1);
        assertThat(store.snapshot).isEqualTo(new TaskSnapshot<>(1, new State("SFO", 3000, "keep")));
    }

    private TaskStatePatchExecutor<State, Patch> executor(Store store) {
        return new TaskStatePatchExecutor<>(store,
                (state, patch) -> new State(patch.destination() == null ? state.destination() : patch.destination(),
                        patch.budget() == null ? state.budget() : patch.budget(), state.taskId()));
    }

    private record State(String destination, int budget, String taskId) {
    }

    private record Patch(String destination, Integer budget) {
    }

    private static final class Store implements TaskStateStore<State> {

        private TaskSnapshot<State> snapshot;

        private boolean conflictOnNextSave;

        private int saves;

        private Store(TaskSnapshot<State> snapshot) {
            this.snapshot = snapshot;
        }

        public TaskSnapshot<State> create(TaskKey key, State initialState) {
            throw new UnsupportedOperationException();
        }

        public TaskSnapshot<State> load(TaskKey key) {
            assertThat(key).isEqualTo(KEY);
            return snapshot;
        }

        public TaskSnapshot<State> save(TaskKey key, StateUpdate<State> update) {
            assertThat(key).isEqualTo(KEY);
            saves++;
            if (conflictOnNextSave) {
                conflictOnNextSave = false;
                snapshot = new TaskSnapshot<>(snapshot.version() + 1, new State("SFO", 3000, "keep"));
            }
            if (snapshot.version() != update.expectedVersion())
                throw new OptimisticLockingFailureException("concurrent update");
            snapshot = new TaskSnapshot<>(snapshot.version() + 1, update.state());
            return snapshot;
        }

    }

}
