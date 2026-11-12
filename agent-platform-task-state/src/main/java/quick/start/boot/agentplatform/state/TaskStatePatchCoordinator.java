package quick.start.boot.agentplatform.state;

import java.util.Objects;
import org.springframework.dao.OptimisticLockingFailureException;

/** 对结构化补丁作显式审查，并在通过后执行一次 CAS 提交；不会自动重审或重试。 */
public final class TaskStatePatchCoordinator<S, P> {

    private final TaskStateStore<S> store;

    private final TaskStatePatchReviewer<S, P> reviewer;

    public TaskStatePatchCoordinator(TaskStateStore<S> store, TaskStatePatchReviewer<S, P> reviewer) {
        this.store = Objects.requireNonNull(store, "store");
        this.reviewer = Objects.requireNonNull(reviewer, "reviewer");
    }

    public TaskStatePatchResult<S> apply(TaskKey key, TaskSnapshot<S> observed, TaskStatePatch<P> patch) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(observed, "observed");
        Objects.requireNonNull(patch, "patch");
        if (observed.version() != patch.expectedVersion())
            throw new IllegalArgumentException("patch version must match observed snapshot");

        var current = store.load(key);
        var resolution = Objects.requireNonNull(reviewer.review(observed, current, patch.changes()), "resolution");
        return resolve(key, observed, current, resolution);
    }

    private TaskStatePatchResult<S> resolve(TaskKey key, TaskSnapshot<S> observed, TaskSnapshot<S> current,
            TaskStatePatchResolution<S> resolution) {
        return resolution.accept(new TaskStatePatchResolution.Visitor<>() {

            public TaskStatePatchResult<S> apply(S state) {
                if (current.version() != observed.version())
                    return new TaskStatePatchResult.Conflict<>(current, java.util.List.of(),
                            "stale patch requires explicit rebase approval");
                return commit(key, current, state, java.util.Optional.empty());
            }

            public TaskStatePatchResult<S> rebase(S state, String reason) {
                return commit(key, current, state, java.util.Optional.of(reason));
            }

            public TaskStatePatchResult<S> clarify(java.util.List<String> questions) {
                return new TaskStatePatchResult.ClarificationRequired<>(current, questions);
            }

            public TaskStatePatchResult<S> conflict(java.util.List<String> fields, String reason) {
                return new TaskStatePatchResult.Conflict<>(current, fields, reason);
            }

            public TaskStatePatchResult<S> reject(String reason) {
                return new TaskStatePatchResult.Rejected<>(current, reason);
            }

        });
    }

    private TaskStatePatchResult<S> commit(TaskKey key, TaskSnapshot<S> current, S nextState,
            java.util.Optional<String> rebaseReason) {
        try {
            return new TaskStatePatchResult.Applied<>(store.save(key, new StateUpdate<>(current.version(), nextState)),
                    rebaseReason);
        }
        catch (OptimisticLockingFailureException concurrentChange) {
            return new TaskStatePatchResult.Conflict<>(store.load(key), java.util.List.of(),
                    "state changed while saving; review the patch again");
        }
    }

}
