package quick.start.boot.agentplatform.springai;

import java.time.Duration;
import java.util.Objects;

/** 定义及请求可收紧的执行上限；null 字段继承外层配置，不表示无限制。 */
public record AgentExecutionPolicy(Duration executionTimeout, Duration streamIdleTimeout, AgentExecutionLimits limits) {

    public static final AgentExecutionPolicy INHERIT = new AgentExecutionPolicy(null, null, null);

    public AgentExecutionPolicy {
        validateDuration(executionTimeout);
        validateDuration(streamIdleTimeout);
    }

    private static void validateDuration(Duration value) {
        if (value != null && (value.isZero() || value.isNegative())) {
            throw new IllegalArgumentException("execution duration must be positive");
        }
        if (value != null) {
            value.toNanos();
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    /** 组合两层上限，任何一层都不能放宽另一层的约束。 */
    public AgentExecutionPolicy restrict(AgentExecutionPolicy other) {
        Objects.requireNonNull(other, "policy");
        return new AgentExecutionPolicy(min(executionTimeout, other.executionTimeout),
                min(streamIdleTimeout, other.streamIdleTimeout), restrictLimits(other.limits));
    }

    private AgentExecutionLimits restrictLimits(AgentExecutionLimits other) {
        if (limits == null) {
            return other;
        }
        if (other == null) {
            return limits;
        }
        return new AgentExecutionLimits(Math.min(limits.maxToolCalls(), other.maxToolCalls()),
                Math.min(limits.maxChildCalls(), other.maxChildCalls()), Math.min(limits.maxDepth(), other.maxDepth()));
    }

    private static Duration min(Duration first, Duration second) {
        if (first == null) {
            return second;
        }
        if (second == null) {
            return first;
        }
        return first.compareTo(second) <= 0 ? first : second;
    }

    public static final class Builder {

        private Duration executionTimeout;

        private Duration streamIdleTimeout;

        private AgentExecutionLimits limits;

        private Builder() {
        }

        public Builder executionTimeout(Duration value) {
            executionTimeout = Objects.requireNonNull(value, "executionTimeout");
            return this;
        }

        public Builder streamIdleTimeout(Duration value) {
            streamIdleTimeout = Objects.requireNonNull(value, "streamIdleTimeout");
            return this;
        }

        public Builder limits(AgentExecutionLimits value) {
            limits = Objects.requireNonNull(value, "limits");
            return this;
        }

        public AgentExecutionPolicy build() {
            return new AgentExecutionPolicy(executionTimeout, streamIdleTimeout, limits);
        }

    }

}
