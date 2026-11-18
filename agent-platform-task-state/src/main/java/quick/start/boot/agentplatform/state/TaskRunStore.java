package quick.start.boot.agentplatform.state;

import java.util.List;

/**
 * Optional durable task interaction and event-log contract, independent of chat memory.
 */
public interface TaskRunStore<S> {

    /**
     * Idempotently creates a task and its first event; repeated creation does not
     * overwrite state.
     */
    TaskRunSnapshot<S> create(TaskKey key, S initialState, String eventId);

    TaskRunSnapshot<S> load(TaskKey key);

    /**
     * Applies a legal lifecycle transition and appends one event atomically. Repeating
     * the same eventId and command is idempotent; reusing the eventId for a different
     * command is rejected.
     */
    TaskRunSnapshot<S> transition(TaskKey key, TaskRunCommand<S> command);

    /**
     * Returns events strictly after cursor in ascending order; callers persist the last
     * received cursor.
     */
    List<TaskRunEvent> eventsAfter(TaskKey key, long cursor, int limit);

}
