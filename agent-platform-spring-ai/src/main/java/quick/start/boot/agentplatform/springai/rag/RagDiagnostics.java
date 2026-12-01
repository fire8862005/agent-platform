package quick.start.boot.agentplatform.springai.rag;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.springframework.ai.rag.Query;
import quick.start.boot.agentplatform.springai.AgentRequestContext;

/** RAG 治理组件的可选执行关联、共享虚拟线程执行器与安全标签净化；禁止记录查询或文档正文。 */
final class RagDiagnostics {

    private static final Executor DEFAULT_EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();

    private RagDiagnostics() {
    }

    static Executor defaultExecutor() {
        return DEFAULT_EXECUTOR;
    }

    static <T> TimedOutcome<T> executeWithTimeout(Supplier<T> task, Duration timeout, Executor executor,
            String interruptMessage) {
        FutureTask<T> future = new FutureTask<>(task::get);
        try {
            executor.execute(future);
            return TimedOutcome.succeeded(future.get(timeout.toNanos(), TimeUnit.NANOSECONDS));
        }
        catch (TimeoutException timeoutException) {
            future.cancel(true);
            return TimedOutcome.timedOut();
        }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw new IllegalStateException(interruptMessage, interrupted);
        }
        catch (Exception error) {
            return TimedOutcome.failed(error);
        }
    }

    static String executionId(Query query) {
        if (query == null || query.context() == null) {
            return "unmanaged";
        }
        Object value = query.context().get(AgentRequestContext.ADVISOR_CONTEXT_KEY);
        if (value instanceof AgentRequestContext execution) {
            return execution.executionId();
        }
        return "unmanaged";
    }

    static AgentRequestContext requestContext(Query query) {
        if (query == null || query.context() == null) {
            return null;
        }
        Object value = query.context().get(AgentRequestContext.ADVISOR_CONTEXT_KEY);
        return value instanceof AgentRequestContext execution ? execution : null;
    }

    static String label(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        return value.substring(0, Math.min(value.length(), 128)).replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]", "_");
    }

    static void logDegradation(Logger log, String event, String executionId, String name, TimedOutcome<?> outcome,
            Duration timeout, String fallbackReason) {
        if (outcome.status() == OutcomeStatus.TIMEOUT) {
            log.warn("{} executionId={} name={} reason=timeout timeoutMs={}", event, executionId, label(name),
                    timeout.toMillis());
            return;
        }
        if (outcome.status() == OutcomeStatus.ERROR) {
            log.warn("{} executionId={} name={} reason=error errorType={}", event, executionId, label(name),
                    errorType(outcome.error()));
            return;
        }
        log.warn("{} executionId={} name={} reason={}", event, executionId, label(name), fallbackReason);
    }

    static String requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    static Duration requirePositive(Duration value, String field) {
        Objects.requireNonNull(value, field);
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(field + " must be positive");
        }
        return value;
    }

    static int requirePositive(int value, String field) {
        if (value < 1) {
            throw new IllegalArgumentException(field + " must be positive");
        }
        return value;
    }

    static String errorType(Throwable error) {
        if (error == null) {
            return "unknown";
        }
        Throwable cause = error.getCause() != null ? error.getCause() : error;
        return cause.getClass().getSimpleName();
    }

    enum OutcomeStatus {

        SUCCEEDED, TIMEOUT, ERROR

    }

    record TimedOutcome<T>(OutcomeStatus status, T value, Throwable error) {

        static <T> TimedOutcome<T> succeeded(T value) {
            return new TimedOutcome<>(OutcomeStatus.SUCCEEDED, value, null);
        }

        static <T> TimedOutcome<T> timedOut() {
            return new TimedOutcome<>(OutcomeStatus.TIMEOUT, null, null);
        }

        static <T> TimedOutcome<T> failed(Throwable error) {
            return new TimedOutcome<>(OutcomeStatus.ERROR, null, error);
        }

    }

}
