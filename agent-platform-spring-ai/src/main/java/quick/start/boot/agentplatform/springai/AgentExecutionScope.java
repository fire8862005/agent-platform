package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.core.BoundedExecutionLoop;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.IntFunction;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/** 一个进程内任务的跨轮期限和调用预算；只允许一个活动根执行，子调用可并行。 */
public final class AgentExecutionScope implements AutoCloseable {

    private final long deadline;

    private final AgentExecutionLimits limits;

    private final int maxRounds;

    private int rounds;

    private boolean active;

    private final AtomicBoolean closed = new AtomicBoolean();

    private final AtomicInteger tools = new AtomicInteger();

    private final AtomicInteger children = new AtomicInteger();

    private final Sinks.Empty<Void> termination = Sinks.empty();

    public AgentExecutionScope(Duration timeout, AgentExecutionLimits limits, int maxRounds) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative() || maxRounds < 1) {
            throw new IllegalArgumentException("scope timeout and maxRounds must be positive");
        }
        this.deadline = System.nanoTime() + timeout.toNanos();
        this.limits = Objects.requireNonNull(limits, "limits");
        this.maxRounds = maxRounds;
    }

    public Duration remaining() {
        return Duration.ofNanos(Math.max(0, deadline - System.nanoTime()));
    }

    public boolean isCancelled() {
        return closed.get();
    }

    public void ensureActive() {
        if (closed.get()) {
            throw new CancellationException("execution scope closed");
        }
        if (remaining().isZero()) {
            throw reactor.core.Exceptions
                .propagate(new java.util.concurrent.TimeoutException("scope deadline exceeded"));
        }
    }

    synchronized Runnable enter() {
        ensureActive();
        if (active) {
            throw new IllegalStateException("scope already has an active root");
        }
        if (rounds >= maxRounds) {
            throw new ExecutionLimitException(ExecutionLimitException.Reason.SCOPE_ROUND_BUDGET_EXHAUSTED);
        }
        rounds++;
        active = true;
        return this::release;
    }

    private synchronized void release() {
        active = false;
    }

    void beforeTool() {
        ensureActive();
        if (tools.incrementAndGet() > limits.maxToolCalls()) {
            throw new ExecutionLimitException(ExecutionLimitException.Reason.SCOPE_TOOL_BUDGET_EXHAUSTED);
        }
    }

    void beforeChild(int parentDepth) {
        ensureActive();
        if (parentDepth >= limits.maxDepth()) {
            throw new ExecutionLimitException(ExecutionLimitException.Reason.SCOPE_DEPTH_EXHAUSTED);
        }
        if (children.incrementAndGet() > limits.maxChildCalls()) {
            throw new ExecutionLimitException(ExecutionLimitException.Reason.SCOPE_CHILD_BUDGET_EXHAUSTED);
        }
    }

    private void ensureBeforeDeadline() {
        if (remaining().isZero()) {
            throw reactor.core.Exceptions
                .propagate(new java.util.concurrent.TimeoutException("scope deadline exceeded"));
        }
    }

    <T> Flux<T> guard(Flux<T> source) {
        return Flux.defer(() -> {
            ensureActive();
            return source.timeout(Mono.delay(remaining()), ignored -> Mono.delay(remaining()))
                .timeout(termination.asMono().thenReturn(0L), ignored -> termination.asMono().thenReturn(0L),
                        Flux.error(new CancellationException("execution scope closed")));
        });
    }

    /** 自动为每轮请求绑定同一个 scope；继续判断和下一轮准备由业务提供。 */
    public <T> BoundedExecutionLoop.Result run(IntFunction<AgentRequest> requests, Function<AgentRequest, T> execute,
            BoundedExecutionLoop.Continuation<T> continuation) {
        Objects.requireNonNull(requests, "requests");
        Objects.requireNonNull(execute, "execute");
        Objects.requireNonNull(continuation, "continuation");
        var guardedContinuation = new BoundedExecutionLoop.Continuation<T>() {
            @Override
            public boolean shouldContinue(int round, T result) {
                ensureBeforeDeadline();
                boolean again = continuation.shouldContinue(round, result);
                ensureBeforeDeadline();
                return again;
            }

            @Override
            public void prepareNext(int nextRound, T previousResult) {
                ensureBeforeDeadline();
                continuation.prepareNext(nextRound, previousResult);
                ensureBeforeDeadline();
            }
        };
        return BoundedExecutionLoop.run(maxRounds - 1, this::isCancelled, round -> {
            ensureActive();
            return execute.apply(requests.apply(round).inScope(this));
        }, guardedContinuation);
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            termination.tryEmitEmpty();
        }
    }

}
