package quick.start.boot.agentplatform.core;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.IntFunction;

/** 有界顺序续传；业务决定是否继续及如何准备下一轮，不隐式重试失败轮次。 */
public final class BoundedExecutionLoop {

    private BoundedExecutionLoop() {
    }

    public interface Continuation<T> {

        boolean shouldContinue(int round, T result);

        void prepareNext(int nextRound, T previousResult);

    }

    public enum StopReason {

        COMPLETED, LIMIT_REACHED, CANCELLED

    }

    public record Result(int executedRounds, StopReason reason) {
    }

    /** maxContinuations 不包括首轮；取消只阻止下一阶段，当前轮由调用方的执行器取消。 */
    public static <T> Result run(int maxContinuations, BooleanSupplier cancelled, IntFunction<T> execute,
            Continuation<T> continuation) {
        if (maxContinuations < 0) {
            throw new IllegalArgumentException("maxContinuations must not be negative");
        }
        Objects.requireNonNull(cancelled, "cancelled");
        Objects.requireNonNull(execute, "execute");
        Objects.requireNonNull(continuation, "continuation");
        int executed = 0;
        for (int round = 0;; round++) {
            if (cancelled.getAsBoolean()) {
                return new Result(executed, StopReason.CANCELLED);
            }
            T result = execute.apply(round);
            executed++;
            if (cancelled.getAsBoolean()) {
                return new Result(executed, StopReason.CANCELLED);
            }
            boolean again = continuation.shouldContinue(round, result);
            if (cancelled.getAsBoolean()) {
                return new Result(executed, StopReason.CANCELLED);
            }
            if (!again) {
                return new Result(executed, StopReason.COMPLETED);
            }
            if (round == maxContinuations) {
                return new Result(executed, StopReason.LIMIT_REACHED);
            }
            continuation.prepareNext(round + 1, result);
        }
    }

}
