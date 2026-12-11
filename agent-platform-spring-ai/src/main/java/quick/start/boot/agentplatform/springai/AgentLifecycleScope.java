package quick.start.boot.agentplatform.springai;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import reactor.core.scheduler.Schedulers;

/** 串行化用户生命周期回调与终止清理；超时/取消异步收尾不阻塞终态传播，清理与终态回调至多执行一次。 */
final class AgentLifecycleScope<T> {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AgentLifecycleScope.class);

    private static final PendingTermination CANCEL = new PendingCancel();

    private final Supplier<? extends AgentExecutionLifecycle<T>> factory;

    private final ReentrantLock lock = new ReentrantLock();

    private final AtomicReference<PendingTermination> pending = new AtomicReference<>();

    private AgentExecutionLifecycle<T> lifecycle;

    private boolean ended;

    private boolean closed;

    private String executionId;

    AgentLifecycleScope(Supplier<? extends AgentExecutionLifecycle<T>> factory) {
        this.factory = factory;
    }

    void start(AgentRequestContext context) {
        lock.lock();
        try {
            context.ensureActive();
            if (!ended && pending.get() == null) {
                executionId = context.executionId();
                lifecycle = Objects.requireNonNull(factory.get(), "lifecycle factory returned null");
                // 工厂可能迟到返回；终止状态不依赖本对象的回调锁。
                context.ensureActive();
                if (pending.get() == null) {
                    lifecycle.onStart(context);
                }
            }
        }
        finally {
            lock.unlock();
            drainIfUncontended();
        }
    }

    void prepared(AgentPreparationResult result, AgentPreparationContext context) {
        lock.lock();
        try {
            context.ensureActive();
            if (!ended && pending.get() == null && lifecycle != null) {
                lifecycle.onPrepared(result, context);
            }
            context.ensureActive();
        }
        finally {
            lock.unlock();
            drainIfUncontended();
        }
    }

    void result(T value) {
        lock.lock();
        try {
            if (!ended && pending.get() == null && lifecycle != null) {
                lifecycle.onResult(value);
            }
        }
        finally {
            lock.unlock();
            drainIfUncontended();
        }
    }

    void complete(AgentRequestContext context) {
        lock.lock();
        try {
            context.ensureActive();
            if (!ended && pending.get() == null) {
                // 成功回调或清理失败时，交由执行器走失败路径。
                if (lifecycle != null) {
                    lifecycle.onComplete();
                }
                context.ensureActive();
                close();
                if (pending.get() == null && !context.inactive()) {
                    ended = true;
                }
            }
        }
        finally {
            lock.unlock();
            drainIfUncontended();
        }
    }

    void fail(Throwable error) {
        fail(error, null);
    }

    void fail(Throwable error, AtomicBoolean delivered) {
        pending.compareAndSet(null, new PendingFail(error, delivered));
        drainIfUncontended();
    }

    void failAsync(Throwable error, AtomicBoolean delivered) {
        pending.compareAndSet(null, new PendingFail(error, delivered));
        Schedulers.boundedElastic().schedule(this::drainIfUncontended);
    }

    void cancel() {
        pending.compareAndSet(null, CANCEL);
        drainIfUncontended();
    }

    void cancelAsync() {
        pending.compareAndSet(null, CANCEL);
        Schedulers.boundedElastic().schedule(this::drainIfUncontended);
    }

    private void drainIfUncontended() {
        if (pending.get() != null && lock.tryLock()) {
            try {
                drainLocked();
            }
            finally {
                lock.unlock();
            }
        }
    }

    private void drainLocked() {
        PendingTermination termination = pending.get();
        if (ended || termination == null) {
            return;
        }
        ended = true;
        if (termination instanceof PendingFail fail) {
            finishFailure(fail.error(), fail.delivered());
        }
        else {
            finishCancel();
        }
    }

    private void finishFailure(Throwable error, AtomicBoolean delivered) {
        try {
            if (lifecycle != null) {
                lifecycle.onError(error);
            }
        }
        catch (RuntimeException | Error callbackError) {
            recordFailureDiagnostic(error, callbackError, delivered, "agent.lifecycle.error.failed");
        }
        try {
            close();
        }
        catch (RuntimeException | Error cleanupError) {
            recordFailureDiagnostic(error, cleanupError, delivered, "agent.lifecycle.close.failed");
        }
    }

    private void recordFailureDiagnostic(Throwable primary, Throwable secondary, AtomicBoolean delivered,
            String event) {
        if (delivered != null && delivered.get()) {
            log.warn("Agent 终止后的生命周期清理失败：{}。", ExecutionDiagnostics.typeName(secondary));
            log.debug("{} executionId={} errorType={} diagnostics={}", event, executionId,
                    secondary.getClass().getName(), ExecutionDiagnostics.describe(secondary));
        }
        else {
            ExecutionFailures.suppress(primary, secondary);
        }
    }

    private void finishCancel() {
        Throwable failure = null;
        try {
            if (lifecycle != null) {
                lifecycle.onCancel();
            }
        }
        catch (RuntimeException | Error error) {
            failure = error;
        }
        try {
            close();
        }
        catch (RuntimeException | Error error) {
            if (failure == null) {
                failure = error;
            }
            else {
                ExecutionFailures.suppress(failure, error);
            }
        }
        // 取消后没有可交付的错误通道；保留关联与安全位置，业务可在回调中实现持久化重试。
        if (failure != null) {
            log.warn("Agent 取消后的资源清理失败：{}。", ExecutionDiagnostics.typeName(failure));
            log.debug("agent.lifecycle.cancel.failed executionId={} errorType={} diagnostics={}", executionId,
                    failure.getClass().getName(), ExecutionDiagnostics.describe(failure));
        }
    }

    private void close() {
        if (!closed) {
            closed = true;
            if (lifecycle != null) {
                lifecycle.close();
            }
        }
    }

    private sealed interface PendingTermination permits PendingFail, PendingCancel {

    }

    private record PendingFail(Throwable error, AtomicBoolean delivered) implements PendingTermination {

    }

    private record PendingCancel() implements PendingTermination {

    }

}
