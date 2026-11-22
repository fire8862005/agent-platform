package quick.start.boot.agentplatform.springai;

import java.util.Objects;
import quick.start.boot.agentplatform.core.ExecutionMetadata;

/** 框架执行测量出口；实现方决定指标后端和聚合维度，不解释业务含义。 */
@FunctionalInterface
public interface AgentExecutionMetrics {

    AgentExecutionMetrics NOOP = measurement -> {
    };

    void record(Measurement measurement);

    enum Outcome {

        SUCCEEDED, BLOCKED, FAILED, TIMED_OUT, CANCELLED

    }

    record Usage(String model, Integer inputTokens, Integer outputTokens, Integer totalTokens) {
        public Usage {
            model = model == null || model.isBlank() ? "unknown" : model;
            if (inputTokens != null && inputTokens < 0 || outputTokens != null && outputTokens < 0
                    || totalTokens != null && totalTokens < 0) {
                throw new IllegalArgumentException("token counts must not be negative");
            }
        }

        public boolean known() {
            return inputTokens != null || outputTokens != null || totalTokens != null;
        }
    }

    record Measurement(String executionId, ExecutionMetadata metadata, String mode, Outcome outcome, long durationMs,
            int toolCallCount, Usage usage) {
        public Measurement {
            Objects.requireNonNull(executionId, "executionId");
            Objects.requireNonNull(metadata, "metadata");
            Objects.requireNonNull(mode, "mode");
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(usage, "usage");
            if (durationMs < 0 || toolCallCount < 0) {
                throw new IllegalArgumentException("execution measurements must not be negative");
            }
        }
    }

}
