package quick.start.boot.agentplatform.state;

/**
 * 业务任务的持久化生命周期状态。{@link #RUNNING} 不表示进行中的模型调用可以恢复。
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
