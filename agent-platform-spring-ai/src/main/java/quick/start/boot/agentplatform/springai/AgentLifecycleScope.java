package quick.start.boot.agentplatform.springai;

import java.util.Objects;
import java.util.function.Supplier;

/** 串行化阻塞回调与取消，同一终态阶段不重复调用，清理最多执行一次。 */
final class AgentLifecycleScope<T> {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AgentLifecycleScope.class);

    private final Supplier<? extends AgentExecutionLifecycle<T>> factory;

    private AgentExecutionLifecycle<T> lifecycle;

    private boolean ended;

    private boolean closed;

    private String executionId;

    AgentLifecycleScope(Supplier<? extends AgentExecutionLifecycle<T>> factory) {
        this.factory = factory;
    }

    synchronized void start(AgentRequestContext context) {
        if (!ended) {
            executionId = context.executionId();
            lifecycle = Objects.requireNonNull(factory.get(), "lifecycle factory returned null");
            // 工厂可能迟到返回；终止状态不依赖本对象的回调锁。
            context.ensureActive();
            lifecycle.onStart(context);
        }
    }

    synchronized void prepared(AgentPreparationResult result, AgentPreparationContext context) {
        context.ensureActive();
        if (!ended && lifecycle != null) {
            lifecycle.onPrepared(result, context);
        }
        context.ensureActive();
    }

    synchronized void result(T value) {
        if (!ended && lifecycle != null) {
            lifecycle.onResult(value);
        }
    }

    synchronized void complete() {
        if (!ended) {
            // 成功回调或清理失败时，交由执行器走失败路径。
            if (lifecycle != null) {
                lifecycle.onComplete();
            }
            close();
            ended = true;
        }
    }

    synchronized void fail(Throwable error) {
        if (!ended) {
            ended = true;
            try {
                if (lifecycle != null) {
                    lifecycle.onError(error);
                }
            }
            catch (RuntimeException | Error callbackError) {
                ExecutionFailures.suppress(error, callbackError);
            }
            try {
                close();
            }
            catch (RuntimeException | Error cleanupError) {
                ExecutionFailures.suppress(error, cleanupError);
            }
        }
    }

    synchronized void cancel() {
        if (!ended) {
            ended = true;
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
    }

    private void close() {
        if (!closed) {
            closed = true;
            if (lifecycle != null) {
                lifecycle.close();
            }
        }
    }

}
