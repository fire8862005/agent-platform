package quick.start.boot.agentplatform.core;

import java.util.Objects;

/** 实际执行的身份。执行器为每次调用或订阅分配 ID，业务元数据可以跨订阅复用。 */
public record ExecutionContext(String executionId, ExecutionMetadata metadata, String rootExecutionId,
        String parentExecutionId, int depth) {

    public ExecutionContext(String executionId, ExecutionMetadata metadata) {
        this(executionId, metadata, executionId, null, 0);
    }

    public ExecutionContext {
        if (executionId == null || executionId.isBlank()) {
            throw new IllegalArgumentException("executionId must not be blank");
        }
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(rootExecutionId, "rootExecutionId");
        if (depth < 0 || (depth == 0) != (parentExecutionId == null)) {
            throw new IllegalArgumentException("invalid execution lineage");
        }
    }

}
