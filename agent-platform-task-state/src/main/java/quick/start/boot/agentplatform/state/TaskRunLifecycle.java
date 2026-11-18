package quick.start.boot.agentplatform.state;

import java.util.List;
import java.util.Objects;

/**
 * Framework helper for atomic lifecycle commands; applications retain their domain rules.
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

    public static void requirePending(TaskRunSnapshot<?> observed, TaskRunStatus status, String interactionId,
            String message) {
        Objects.requireNonNull(observed, "observed");
        if (observed.status() != status || observed.pendingInteraction() == null
                || !observed.pendingInteraction().id().equals(interactionId))
            throw new IllegalArgumentException(message);
    }

}
