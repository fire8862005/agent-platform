package quick.start.boot.agentplatform.state.operation;

import java.util.Objects;

/** 业务 DTO 可嵌入此协议；proposal 必须为不可变且可恢复的具体类型。 */
public record TaskOperation<P>(Phase phase, P proposal, OperationApproval approval, Execution execution) {
    public enum Phase {

        PROPOSED, CONFIRMED, SUBMITTING, UNCERTAIN, SUCCEEDED, REJECTED

    }

    public record Execution(String operationKey, String resultId) {
        public Execution {
            Objects.requireNonNull(operationKey, "operationKey");
            if (operationKey.isBlank())
                throw new IllegalArgumentException("blank operationKey");
            if (resultId != null && resultId.isBlank())
                throw new IllegalArgumentException("blank resultId");
        }
    }

    public TaskOperation {
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(proposal, "proposal");
        if ((approval != null) != (phase != Phase.PROPOSED))
            throw new IllegalArgumentException("approval does not match phase");
        if ((execution != null) != requiresExecution(phase))
            throw new IllegalArgumentException("execution does not match phase");
        validateResult(phase, execution);
    }

    public static <P> TaskOperation<P> proposed(P proposal) {
        return new TaskOperation<>(Phase.PROPOSED, proposal, null, null);
    }

    public boolean running() {
        return phase == Phase.SUBMITTING || phase == Phase.UNCERTAIN;
    }

    private static boolean requiresExecution(Phase phase) {
        return switch (phase) {
            case SUBMITTING, UNCERTAIN, SUCCEEDED, REJECTED -> true;
            default -> false;
        };
    }

    private static void validateResult(Phase phase, Execution execution) {
        if (execution == null)
            return;
        if ((execution.resultId() != null) != (phase == Phase.SUCCEEDED))
            throw new IllegalArgumentException("result does not match operation phase");
    }
}
