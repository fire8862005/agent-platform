package quick.start.boot.agentplatform.state;

import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;

/** 对结构化补丁作显式审查，并在通过后执行一次 CAS 提交；不会自动重审或重试。 */
public final class TaskStatePatchCoordinator<S, P> {

    private static final Logger log = LoggerFactory.getLogger(TaskStatePatchCoordinator.class);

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
        String taskId = key.taskId().replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]", "_");
        if (observed.version() != patch.expectedVersion()) {
            log.debug("agent.state.patch.invalid taskId={} observedVersion={} expectedVersion={}", taskId,
                    observed.version(), patch.expectedVersion());
            throw new IllegalArgumentException("patch version must match observed snapshot");
        }

        try {
            var current = store.load(key);
            log.debug("agent.state.patch.review taskId={} observedVersion={} currentVersion={}", taskId,
                    observed.version(), current.version());
            var resolution = Objects.requireNonNull(reviewer.review(observed, current, patch.changes()), "resolution");
            return resolve(key, observed, current, resolution, taskId);
        }
        catch (RuntimeException failure) {
            log.debug("agent.state.patch.failed taskId={} observedVersion={} errorType={}", taskId, observed.version(),
                    failure.getClass().getName());
            throw failure;
        }
    }

    private TaskStatePatchResult<S> resolve(TaskKey key, TaskSnapshot<S> observed, TaskSnapshot<S> current,
            TaskStatePatchResolution<S> resolution, String taskId) {
        return resolution.accept(new TaskStatePatchResolution.Visitor<>() {

            public TaskStatePatchResult<S> apply(S state) {
                if (current.version() != observed.version()) {
                    log.debug(
                            "agent.state.patch.conflict taskId={} reason=stale_snapshot observedVersion={} currentVersion={}",
                            taskId, observed.version(), current.version());
                    return new TaskStatePatchResult.Conflict<>(current, java.util.List.of(),
                            "stale patch requires explicit rebase approval");
                }
                return commit(key, current, state, java.util.Optional.empty(), taskId);
            }

            public TaskStatePatchResult<S> rebase(S state, String reason) {
                return commit(key, current, state, java.util.Optional.of(reason), taskId);
            }

            public TaskStatePatchResult<S> clarify(java.util.List<String> questions) {
                log.debug("agent.state.patch.clarify taskId={} currentVersion={} questionCount={}", taskId,
                        current.version(), questions.size());
                return new TaskStatePatchResult.ClarificationRequired<>(current, questions);
            }

            public TaskStatePatchResult<S> conflict(java.util.List<String> fields, String reason) {
                log.debug(
                        "agent.state.patch.conflict taskId={} reason=reviewer_conflict currentVersion={} fieldCount={}",
                        taskId, current.version(), fields.size());
                return new TaskStatePatchResult.Conflict<>(current, fields, reason);
            }

            public TaskStatePatchResult<S> reject(String reason) {
                log.debug("agent.state.patch.rejected taskId={} currentVersion={}", taskId, current.version());
                return new TaskStatePatchResult.Rejected<>(current, reason);
            }

        });
    }

    private TaskStatePatchResult<S> commit(TaskKey key, TaskSnapshot<S> current, S nextState,
            java.util.Optional<String> rebaseReason, String taskId) {
        try {
            var saved = store.save(key, new StateUpdate<>(current.version(), nextState));
            log.debug("agent.state.patch.applied taskId={} expectedVersion={} savedVersion={} rebased={}", taskId,
                    current.version(), saved.version(), rebaseReason.isPresent());
            return new TaskStatePatchResult.Applied<>(saved, rebaseReason);
        }
        catch (OptimisticLockingFailureException concurrentChange) {
            log.debug("agent.state.patch.conflict taskId={} reason=concurrent_save expectedVersion={}", taskId,
                    current.version());
            return new TaskStatePatchResult.Conflict<>(store.load(key), java.util.List.of(),
                    "state changed while saving; review the patch again");
        }
    }

}
