package quick.start.boot.agentplatform.state;

import java.util.Objects;

/** Durable task state plus a monotonic event cursor for client reconnects. */
public record TaskRunSnapshot<S>(long version, long eventCursor, TaskRunStatus status, S state,
        TaskRunInteraction pendingInteraction) {

    public TaskRunSnapshot {
        if (version < 0 || eventCursor < 1)
            throw new IllegalArgumentException("invalid task run version or event cursor");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(state, "state");
        requirePendingInteraction(status, pendingInteraction);
    }

    static void requirePendingInteraction(TaskRunStatus status, TaskRunInteraction interaction) {
        if (status == TaskRunStatus.WAITING_FOR_INPUT
                && (interaction == null || interaction.type() != TaskRunInteraction.Type.INPUT))
            throw new IllegalArgumentException("input interaction is required while waiting for input");
        if (status == TaskRunStatus.WAITING_FOR_APPROVAL
                && (interaction == null || interaction.type() != TaskRunInteraction.Type.APPROVAL))
            throw new IllegalArgumentException("approval interaction is required while waiting for approval");
        if (status != TaskRunStatus.WAITING_FOR_INPUT && status != TaskRunStatus.WAITING_FOR_APPROVAL
                && interaction != null)
            throw new IllegalArgumentException("pending interaction is only valid for waiting tasks");
    }

}
