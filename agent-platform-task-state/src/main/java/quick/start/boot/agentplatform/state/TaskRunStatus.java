package quick.start.boot.agentplatform.state;

/**
 * Persisted lifecycle for a business task; RUNNING does not imply an in-flight model call
 * can be resumed.
 */
public enum TaskRunStatus {

    CREATED, RUNNING, WAITING_FOR_INPUT, WAITING_FOR_APPROVAL, COMPLETED, FAILED, CANCELLED;

    public boolean canTransitionTo(TaskRunStatus next) {
        return switch (this) {
            case CREATED -> next == RUNNING || next == WAITING_FOR_INPUT || next == WAITING_FOR_APPROVAL
                    || next == CANCELLED || next == FAILED;
            case RUNNING -> next == RUNNING || next == WAITING_FOR_INPUT || next == WAITING_FOR_APPROVAL
                    || next == COMPLETED || next == FAILED || next == CANCELLED;
            case WAITING_FOR_INPUT, WAITING_FOR_APPROVAL -> next == RUNNING || next == CANCELLED;
            case COMPLETED, FAILED, CANCELLED -> false;
        };
    }

}
