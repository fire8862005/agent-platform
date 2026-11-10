package quick.start.boot.agentplatform.springai;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** 本次准备的治理视图。用户回调不持有资源登记锁，终止可独立取消 I/O。 */
public final class AgentPreparationContext {

    private final AgentRequestContext execution;

    private final Set<Entry> entries = new LinkedHashSet<>();

    private final java.util.IdentityHashMap<AutoCloseable, Entry> resources = new java.util.IdentityHashMap<>();

    private boolean ended;

    private boolean abnormal;

    private boolean resourcesClosed;

    AgentPreparationContext(AgentRequestContext execution) {
        this.execution = execution;
    }

    public Duration remaining() {
        return execution.remaining();
    }

    /** 供准备阶段的外部调用日志关联本次执行，不依赖线程上下文。 */
    public String executionId() {
        return execution.executionId();
    }

    public void ensureActive() {
        execution.ensureActive();
    }

    /** 移交关闭所有权；返回句柄可提前解除并关闭，实际资源最多关闭一次。 */
    public AutoCloseable register(AutoCloseable resource) {
        return add(Objects.requireNonNull(resource, "resource"), false);
    }

    /** 仅异常终止时通知；close 返回句柄只解除通知，不执行动作。 */
    public AutoCloseable onTermination(Runnable action) {
        Objects.requireNonNull(action, "action");
        return add(action::run, true);
    }

    private AutoCloseable add(AutoCloseable action, boolean notification) {
        Entry entry;
        boolean run;
        boolean endedSnapshot;
        synchronized (entries) {
            entry = notification ? new Entry(action, true)
                    : resources.computeIfAbsent(action, key -> new Entry(key, false));
            endedSnapshot = ended;
            run = ended || !notification && resourcesClosed;
            if (!run && !entry.done.get()) {
                entries.add(entry);
            }
        }
        if (run) {
            finishLate(entry, !notification || endedSnapshot && abnormal, endedSnapshot);
        }
        return () -> {
            synchronized (entries) {
                entries.remove(entry);
            }
            entry.finish(!notification);
        };
    }

    private void finishLate(Entry entry, boolean invoke, boolean alreadyEnded) {
        try {
            entry.finish(invoke);
        }
        catch (RuntimeException | Error error) {
            if (!alreadyEnded) {
                terminateAfterFailure(error);
            }
            throw error;
        }
    }

    private void terminateAfterFailure(Throwable primary) {
        try {
            end(true);
        }
        catch (RuntimeException | Error error) {
            ExecutionFailures.suppress(primary, error);
        }
    }

    void prepareCompletion() {
        ArrayList<Entry> pending;
        synchronized (entries) {
            if (ended || resourcesClosed) {
                return;
            }
            resourcesClosed = true;
            pending = new ArrayList<>(entries.stream().filter(entry -> !entry.notification).toList());
            entries.removeAll(pending);
        }
        Throwable failure = finish(pending, false);
        if (failure != null) {
            terminateAfterFailure(failure);
            throw propagate(failure);
        }
    }

    void end(boolean failed) {
        if (!failed) {
            prepareCompletion();
        }
        ArrayList<Entry> pending;
        synchronized (entries) {
            if (ended) {
                return;
            }
            abnormal = failed;
            ended = true;
            pending = new ArrayList<>(entries);
            entries.clear();
        }
        Throwable failure = finish(pending, failed);
        if (failure != null) {
            throw propagate(failure);
        }
    }

    private static Throwable finish(ArrayList<Entry> pending, boolean failed) {
        Throwable failure = null;
        for (var entry : pending) {
            try {
                entry.finish(!entry.notification || failed);
            }
            catch (RuntimeException | Error error) {
                if (failure == null) {
                    failure = error;
                }
                else {
                    ExecutionFailures.suppress(failure, error);
                }
            }
        }
        return failure;
    }

    private static RuntimeException propagate(Throwable failure) {
        if (failure instanceof Error error) {
            throw error;
        }
        return (RuntimeException) failure;
    }

    private static final class Entry {

        private final AutoCloseable action;

        private final boolean notification;

        private final java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();

        private Entry(AutoCloseable action, boolean notification) {
            this.action = action;
            this.notification = notification;
        }

        private void finish(boolean invoke) {
            if (done.compareAndSet(false, true) && invoke) {
                try {
                    action.close();
                }
                catch (Exception error) {
                    throw reactor.core.Exceptions.propagate(error);
                }
            }
        }

    }

}
