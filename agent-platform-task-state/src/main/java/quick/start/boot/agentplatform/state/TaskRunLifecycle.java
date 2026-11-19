package quick.start.boot.agentplatform.state;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.dao.OptimisticLockingFailureException;

/**
 * 以原子命令执行任务生命周期迁移，领域规则由应用负责。
 */
public final class TaskRunLifecycle<S> {

    private final TaskRunStore<S> store;

    public TaskRunLifecycle(TaskRunStore<S> store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    public TaskRunSnapshot<S> create(TaskKey key, S state, String eventId) {
        return store.create(key, state, eventId);
    }

    public TaskRunSnapshot<S> load(TaskKey key) {
        return store.load(key);
    }

    public TaskRunSnapshot<S> transition(TaskKey key, TaskRunSnapshot<S> observed, TaskRunStatus status, S state,
            TaskRunInteraction pendingInteraction, String eventId, String eventType, String eventPayload) {
        Objects.requireNonNull(observed, "observed");
        return store.transition(key, new TaskRunCommand<>(observed.version(), status, state, pendingInteraction,
                eventId, eventType, eventPayload));
    }

    public List<TaskRunEvent> eventsAfter(TaskKey key, long cursor, int limit) {
        return store.eventsAfter(key, cursor, limit);
    }

    /**
     * 对当前输入只消费一次。状态决策不得执行有副作用的操作。
     */
    public TaskRunSnapshot<S> resumeInput(TaskKey key, String interactionId, Function<TaskRunSnapshot<S>, S> nextState,
            String eventType, String eventPayload) {
        var observed = load(key);
        if (!matchesPending(observed, TaskRunStatus.WAITING_FOR_INPUT, interactionId))
            throw new StaleInteractionException();
        var state = nextState.apply(observed);
        try {
            // 为本次认领生成独立标识，避免把存储层的幂等重放误判为认领成功。
            return transition(key, observed, TaskRunStatus.RUNNING, state, null, UUID.randomUUID().toString(),
                    eventType, eventPayload);
        }
        catch (OptimisticLockingFailureException conflict) {
            throw new StaleInteractionException();
        }
    }

    public static void requirePending(TaskRunSnapshot<?> observed, TaskRunStatus status, String interactionId,
            String message) {
        if (!matchesPending(observed, status, interactionId))
            throw new IllegalArgumentException(message);
    }

    private static boolean matchesPending(TaskRunSnapshot<?> observed, TaskRunStatus status, String interactionId) {
        Objects.requireNonNull(observed, "observed");
        return observed.status() == status && observed.pendingInteraction() != null
                && observed.pendingInteraction().id().equals(interactionId);
    }

    public static final class StaleInteractionException extends IllegalArgumentException {

        private StaleInteractionException() {
            super("input does not match the current pending interaction");
        }

    }

}
