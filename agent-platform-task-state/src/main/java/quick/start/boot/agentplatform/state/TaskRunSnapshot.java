package quick.start.boot.agentplatform.state;

import java.util.Objects;

/**
 * 持久化任务状态及单调递增的事件游标，用于客户端重连。
 */
public record TaskRunSnapshot<S>(long version, long eventCursor, TaskRunStatus status, S state,
        TaskRunInteraction pendingInteraction, TaskRunLease lease) {

    public TaskRunSnapshot {
        if (version < 0 || eventCursor < 1)
            throw new IllegalArgumentException("invalid task run version or event cursor");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(state, "state");
        requirePendingInteraction(status, pendingInteraction);
        if (lease != null && status != TaskRunStatus.RUNNING)
            throw new IllegalArgumentException("only RUNNING tasks may hold a lease");
    }

    static void requirePendingInteraction(TaskRunStatus status, TaskRunInteraction interaction) {
        switch (status) {
            case WAITING_FOR_INPUT -> {
                if (interaction == null || interaction.type() != TaskRunInteraction.Type.INPUT) {
                    throw new IllegalArgumentException("input interaction is required while waiting for input");
                }
            }
            case WAITING_FOR_APPROVAL -> {
                if (interaction == null || interaction.type() != TaskRunInteraction.Type.APPROVAL) {
                    throw new IllegalArgumentException("approval interaction is required while waiting for approval");
                }
            }
            default -> {
                if (interaction != null) {
                    throw new IllegalArgumentException("pending interaction is only valid for waiting tasks");
                }
            }
        }
    }

}
