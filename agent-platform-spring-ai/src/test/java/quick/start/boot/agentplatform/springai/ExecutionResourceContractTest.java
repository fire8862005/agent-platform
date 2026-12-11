package quick.start.boot.agentplatform.springai;

import tools.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.*;

@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
class ExecutionResourceContractTest {

    private AgentRequestContext execution() {
        return new AgentRequestContext("resources", ignored -> List.of(), new ObjectMapper());
    }

    @ParameterizedTest
    @ValueSource(strings = { "complete", "fail", "cancel" })
    void lifecycleIgnoresCallbacksAfterItsFirstTerminalAndClosesOnce(String terminal) {
        var context = execution();
        var calls = new ArrayList<String>();
        var scope = new AgentLifecycleScope<String>(() -> new AgentExecutionLifecycle<>() {
            public void onPrepared(AgentPreparationResult result, AgentPreparationContext preparation) {
                calls.add("prepared");
            }

            public void onResult(String result) {
                calls.add(result);
            }

            public void onComplete() {
                calls.add("complete");
            }

            public void onError(Throwable error) {
                calls.add("fail");
            }

            public void onCancel() {
                calls.add("cancel");
            }

            public void close() {
                calls.add("close");
            }
        });
        // 工厂尚未启动时，结果不能交付给不存在的生命周期。
        scope.result("before-start");
        scope.prepared(AgentPreparationResult.empty(), context.preparation());
        scope.start(context);
        scope.prepared(AgentPreparationResult.empty(), context.preparation());
        scope.result("result");
        switch (terminal) {
            case "complete" -> scope.complete(context);
            case "fail" -> scope.fail(new IllegalStateException());
            case "cancel" -> scope.cancel();
            default -> throw new AssertionError(terminal);
        }
        scope.prepared(AgentPreparationResult.empty(), context.preparation());
        scope.result("late");
        scope.complete(context);
        scope.fail(new IllegalStateException());
        scope.cancel();
        assertThat(calls).containsExactly("prepared", "result", terminal, "close");
    }

    @Test
    void cancellationKeepsTheCallbackFailureAndSuppressesCleanupFailure() {
        var callback = new IllegalStateException("callback");
        var cleanup = new IllegalArgumentException("cleanup");
        var scope = new AgentLifecycleScope<String>(() -> new AgentExecutionLifecycle<>() {
            public void onCancel() {
                throw callback;
            }

            public void close() {
                throw cleanup;
            }
        });
        scope.start(execution());
        assertThatCode(scope::cancel).doesNotThrowAnyException();
        assertThat(callback.getSuppressed()).containsExactly(cleanup);
        scope.cancel();
        assertThat(callback.getSuppressed()).containsExactly(cleanup);
    }

    @Test
    void cleanupFailureAfterSuccessCannotCloseTheLifecycleAgainDuringFailureHandling() {
        var closes = new AtomicInteger();
        var errors = new AtomicInteger();
        var failure = new IllegalStateException("cleanup");
        var scope = new AgentLifecycleScope<String>(() -> new AgentExecutionLifecycle<>() {
            public void onError(Throwable error) {
                errors.incrementAndGet();
            }

            public void close() {
                closes.incrementAndGet();
                throw failure;
            }
        });
        var context = execution();
        scope.start(context);
        assertThatThrownBy(() -> scope.complete(context)).isSameAs(failure);
        scope.fail(failure);
        assertThat(errors).hasValue(1);
        assertThat(closes).hasValue(1);
        assertThat(failure.getSuppressed()).isEmpty();
    }

    @Test
    void cancellationReportsCleanupOnlyFailureOnce(org.springframework.boot.test.system.CapturedOutput output) {
        var closes = new AtomicInteger();
        var scope = new AgentLifecycleScope<String>(() -> new AgentExecutionLifecycle<>() {
            public void close() {
                closes.incrementAndGet();
                throw new IllegalStateException("private-cleanup");
            }
        });
        scope.start(execution());
        scope.cancel();
        scope.cancel();
        assertThat(closes).hasValue(1);
        assertThat(output.getOut())
            .contains("agent.lifecycle.cancel.failed executionId=resources errorType=java.lang.IllegalStateException")
            .doesNotContain("private-cleanup");
    }

    @Test
    void lateResourcesCloseImmediatelyWhileNotificationsWaitForTheActualOutcome() throws Exception {
        var context = execution().preparation();
        var closes = new AtomicInteger();
        var notices = new AtomicInteger();
        AutoCloseable resource = closes::incrementAndGet;
        var handle = context.register(resource);
        context.prepareCompletion();
        context.prepareCompletion();
        context.register(resource).close();
        handle.close();
        assertThat(closes).hasValue(1);

        context.register(closes::incrementAndGet);
        assertThat(closes).hasValue(2);
        context.onTermination(notices::incrementAndGet);
        assertThat(notices).hasValue(0);
        context.end(false);
        context.end(true);
        context.onTermination(notices::incrementAndGet).close();
        context.register(closes::incrementAndGet).close();
        assertThat(notices).hasValue(0);
        assertThat(closes).hasValue(3);
    }

    @Test
    void unregisteringNotificationsDoesNotInvokeThemAndLateAbnormalNotificationsRunOnce() throws Exception {
        var context = execution().preparation();
        var notices = new AtomicInteger();
        context.onTermination(notices::incrementAndGet).close();
        context.end(true);
        var handle = context.onTermination(notices::incrementAndGet);
        handle.close();
        context.end(true);
        assertThat(notices).hasValue(1);
    }

    @Test
    void failureOfLateResourceCleanupTerminatesAndRetainsNotificationFailures() {
        var context = execution().preparation();
        context.prepareCompletion();
        var cleanup = new IllegalStateException("cleanup");
        var notification = new IllegalArgumentException("notification");
        context.onTermination(() -> {
            throw notification;
        });
        assertThatThrownBy(() -> context.register(() -> {
            throw cleanup;
        })).isSameAs(cleanup);
        assertThat(cleanup.getSuppressed()).containsExactly(notification);
        var notices = new AtomicInteger();
        context.onTermination(notices::incrementAndGet);
        assertThat(notices).hasValue(1);
    }

    @Test
    void multipleCleanupFailuresRetainTheFirstCauseWithoutSelfSuppression() {
        var context = execution().preparation();
        var first = new IllegalStateException("first");
        var second = new IllegalArgumentException("second");
        context.register(() -> {
            throw first;
        });
        context.register(() -> {
            throw first;
        });
        context.register(() -> {
            throw second;
        });
        assertThatThrownBy(() -> context.end(true)).isSameAs(first);
        assertThat(first.getSuppressed()).containsExactly(second);
    }

    @Test
    void successfulEndBecomesAbnormalWhenItsResourceCleanupFails() {
        var context = execution().preparation();
        var notices = new AtomicInteger();
        var cleanup = new IllegalStateException("cleanup");
        context.onTermination(notices::incrementAndGet);
        context.register(() -> {
            throw cleanup;
        });
        assertThatThrownBy(() -> context.end(false)).isSameAs(cleanup);
        assertThat(notices).hasValue(1);
        context.end(true);
        assertThat(notices).hasValue(1);
    }

}
