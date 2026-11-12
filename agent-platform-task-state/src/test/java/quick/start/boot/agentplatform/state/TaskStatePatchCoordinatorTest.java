package quick.start.boot.agentplatform.state;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.dao.OptimisticLockingFailureException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaskStatePatchCoordinatorTest {

    private static final TaskKey KEY = new TaskKey("tenant", "subject", "task");

    @Test
    void appliesDisjointPatchAgainstLatestStateWhenReviewerApprovesRebase() {
        var observed = snapshot(0, "PEK", 3000);
        var store = new Store(snapshot(1, "PEK", 2500));
        var coordinator = coordinator(store, (base, current, patch) -> new TaskStatePatchResolution.Rebase<>(
                new State(patch.destination(), current.state().budget()), "destination did not change"));

        var result = coordinator.apply(KEY, observed, new TaskStatePatch<>(0, new Patch("CAN")));

        assertThat(result).isInstanceOf(TaskStatePatchResult.Applied.class);
        var applied = (TaskStatePatchResult.Applied<State>) result;
        assertThat(applied.snapshot()).isEqualTo(snapshot(2, "CAN", 2500));
        assertThat(applied.rebaseReason()).contains("destination did not change");
    }

    @Test
    void returnsFieldConflictWithoutSavingWhenReviewerFindsOverlap() {
        var observed = snapshot(0, "PEK", 3000);
        var current = snapshot(1, "SFO", 3000);
        var store = new Store(current);
        var coordinator = coordinator(store,
                (base, latest, patch) -> new TaskStatePatchResolution.Conflict<>(List.of("destination"),
                        "destination changed after it was observed"));

        var result = coordinator.apply(KEY, observed, new TaskStatePatch<>(0, new Patch("CAN")));

        assertThat(result).isEqualTo(new TaskStatePatchResult.Conflict<>(current, List.of("destination"),
                "destination changed after it was observed"));
        assertThat(store.saves).isZero();
    }

    @Test
    void stalePatchCannotUseApplyDecisionWithoutExplicitRebase() {
        var observed = snapshot(0, "PEK", 3000);
        var current = snapshot(1, "PEK", 2500);
        var store = new Store(current);
        var coordinator = coordinator(store, (base, latest, patch) -> new TaskStatePatchResolution.Apply<>(
                new State(patch.destination(), latest.state().budget())));

        var result = coordinator.apply(KEY, observed, new TaskStatePatch<>(0, new Patch("CAN")));

        assertThat(result).isEqualTo(new TaskStatePatchResult.Conflict<>(current, List.of(),
                "stale patch requires explicit rebase approval"));
        assertThat(store.saves).isZero();
    }

    @Test
    void clarificationAndRejectionAreExplicitResultsWithoutSaving() {
        var observed = snapshot(0, "PEK", 3000);
        var store = new Store(observed);
        var clarification = coordinator(store,
                (base, current,
                        patch) -> new TaskStatePatchResolution.ClarificationRequired<>(List.of("which Friday?")))
            .apply(KEY, observed, new TaskStatePatch<>(0, new Patch("Friday")));
        var rejection = coordinator(store,
                (base, current, patch) -> new TaskStatePatchResolution.Rejected<>("outside permitted region"))
            .apply(KEY, observed, new TaskStatePatch<>(0, new Patch("blocked")));

        assertThat(clarification)
            .isEqualTo(new TaskStatePatchResult.ClarificationRequired<>(observed, List.of("which Friday?")));
        assertThat(rejection).isEqualTo(new TaskStatePatchResult.Rejected<>(observed, "outside permitted region"));
        assertThat(store.saves).isZero();
    }

    @Test
    void requiresPatchVersionToMatchItsObservedSnapshot() {
        var store = new Store(snapshot(1, "PEK", 3000));
        var reviews = new AtomicInteger();
        var coordinator = coordinator(store, (base, current, patch) -> {
            reviews.incrementAndGet();
            return new TaskStatePatchResolution.Apply<>(current.state());
        });

        assertThatThrownBy(
                () -> coordinator.apply(KEY, snapshot(0, "PEK", 3000), new TaskStatePatch<>(1, new Patch("CAN"))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("patch version must match observed snapshot");

        assertThat(reviews).hasValue(0);
        assertThat(store.saves).isZero();
    }

    @Test
    void casRaceIsNotRetriedOrSilentlyRebased() {
        var observed = snapshot(0, "PEK", 3000);
        var store = new Store(observed);
        store.conflictOnNextSave = true;
        var reviews = new AtomicInteger();
        var coordinator = coordinator(store, (base, current, patch) -> {
            reviews.incrementAndGet();
            return new TaskStatePatchResolution.Apply<>(new State(patch.destination(), current.state().budget()));
        });

        var result = coordinator.apply(KEY, observed, new TaskStatePatch<>(0, new Patch("CAN")));

        assertThat(reviews).hasValue(1);
        assertThat(result).isEqualTo(new TaskStatePatchResult.Conflict<>(snapshot(1, "SFO", 3000), List.of(),
                "state changed while saving; review the patch again"));
        assertThat(store.snapshot).isEqualTo(snapshot(1, "SFO", 3000));
    }

    @Test
    void resolutionAndResultTypesRejectEmptyOrBlankUserFacingDetails() {
        assertThatThrownBy(() -> new TaskStatePatchResolution.ClarificationRequired<State>(List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TaskStatePatchResolution.ClarificationRequired<State>(List.of(" ")))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TaskStatePatchResolution.Conflict<State>(List.of(), "reason"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TaskStatePatchResolution.Rebase<>(new State("PEK", 3000), " "))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TaskStatePatchResult.ClarificationRequired<>(snapshot(0, "PEK", 3000), List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TaskStatePatchResult.Rejected<>(snapshot(0, "PEK", 3000), " "))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private TaskStatePatchCoordinator<State, Patch> coordinator(Store store,
            TaskStatePatchReviewer<State, Patch> reviewer) {
        return new TaskStatePatchCoordinator<>(store, reviewer);
    }

    private static TaskSnapshot<State> snapshot(long version, String destination, int budget) {
        return new TaskSnapshot<>(version, new State(destination, budget));
    }

    private record State(String destination, int budget) {
    }

    private record Patch(String destination) {
    }

    private static final class Store implements TaskStateStore<State> {

        private TaskSnapshot<State> snapshot;

        private boolean conflictOnNextSave;

        private int saves;

        private Store(TaskSnapshot<State> snapshot) {
            this.snapshot = snapshot;
        }

        public TaskSnapshot<State> create(TaskKey key, State state) {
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
                snapshot = snapshot(1, "SFO", snapshot.state().budget());
            }
            if (snapshot.version() != update.expectedVersion())
                throw new OptimisticLockingFailureException("concurrent update");
            snapshot = snapshot(snapshot.version() + 1, update.state().destination(), update.state().budget());
            return snapshot;
        }

    }

}
