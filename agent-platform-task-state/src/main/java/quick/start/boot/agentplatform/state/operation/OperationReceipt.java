package quick.start.boot.agentplatform.state.operation;

import java.util.Objects;

public record OperationReceipt(Status status, String resultId) {
    public enum Status {

        SUCCEEDED, REJECTED, PENDING, ABSENT

    }

    public OperationReceipt {
        Objects.requireNonNull(status, "status");
        if ((status == Status.SUCCEEDED) != (resultId != null))
            throw new IllegalArgumentException("result does not match receipt status");
        if (resultId != null && resultId.isBlank())
            throw new IllegalArgumentException("blank resultId");
    }

    public static OperationReceipt unknown() {
        return new OperationReceipt(Status.ABSENT, null);
    }
}
