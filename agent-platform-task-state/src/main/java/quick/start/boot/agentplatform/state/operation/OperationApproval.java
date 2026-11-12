package quick.start.boot.agentplatform.state.operation;

import java.time.Instant;
import java.util.Objects;

/** 与确认后整个任务 revision 绑定；任何持久状态变更都会使旧确认失效。 */
public record OperationApproval(long confirmedVersion, Instant expiresAt) {
    public OperationApproval {
        if (confirmedVersion < 0)
            throw new IllegalArgumentException("negative confirmed version");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }
}
