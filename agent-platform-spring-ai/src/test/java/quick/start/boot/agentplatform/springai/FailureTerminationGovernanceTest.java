package quick.start.boot.agentplatform.springai;

import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import quick.start.boot.agentplatform.core.ExecutionEventSink;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** 二次审核 F2（重开）与 F4（新增）行为回归测试：验证锁空闲超时失败回调阻塞与普通业务异常清理阻塞均受同一绝对期限与唯一终态约束。 */
@ExtendWith(OutputCaptureExtension.class)
class FailureTerminationGovernanceTest {

    enum Entrypoint {

        ANSWER_SYNC, ANSWER_STREAM, ENTITY, CHAT_RESPONSE, CHAT_RESPONSE_STREAM

    }

    enum FailureCallback {

        ON_ERROR, FAILURE_CLOSE

    }

    enum FailureCleanupHook {

        RESOURCE_CLOSE, ON_TERMINATION, ON_ERROR, FAILURE_CLOSE

    }

    record StructuredReport(String status) {

    }

    private static AgentClientFactory factory(Duration executionTimeout, AgentExecutionMetrics metrics) {
        var properties = new AgentProperties(2000, 32000, "", executionTimeout, Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP, ExecutionEventSink.NOOP, AgentExecutionLimits.DEFAULT,
                ToolResultPolicy.DEFAULT, metrics);
        return new AgentClientFactory(executor, properties);
    }

    static Stream<Arguments> timeoutFailureCallbacks() {
        return Stream.of(Entrypoint.values())
            .flatMap(entry -> Stream.of(FailureCallback.values()).map(cb -> Arguments.of(entry, cb)));
    }

    static Stream<Arguments> businessFailureCleanups() {
        return Stream.of(Entrypoint.values())
            .flatMap(entry -> Stream.of(FailureCleanupHook.values()).map(hook -> Arguments.of(entry, hook)));
    }

    /** F2（重开）：生命周期锁空闲时发生超时，即使 onError 或失败路径 close 阻塞，调用方在释放 latch 前仍必须立即收到超时错误。 */
    @ParameterizedTest
    @MethodSource("timeoutFailureCallbacks")
    void timeoutDeliversErrorWhileOnErrorOrFailureCloseBlocksWithFreeLock(Entrypoint entrypoint,
            FailureCallback blockingCallback) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closedLatch = new CountDownLatch(1);
        var errorCount = new AtomicInteger();
        var closeCount = new AtomicInteger();
        var historyCommits = new AtomicInteger();
        var completedSuccessfully = new AtomicBoolean();
        var outcomes = new CopyOnWriteArrayList<AgentExecutionMetrics.Outcome>();

        var stalledModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                awaitUninterruptibly(release);
                return new ChatResponse(List.of(new Generation(new AssistantMessage("{\"status\":\"late\"}"))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.never();
            }
        };

        var builder = factory(Duration.ofMillis(180), m -> outcomes.add(m.outcome()))
            .builder("f2-timeout-" + entrypoint + "-" + blockingCallback, ChatClient.builder(stalledModel));
        if (entrypoint == Entrypoint.ANSWER_SYNC || entrypoint == Entrypoint.ANSWER_STREAM) {
            builder.answerHistory(countingHistory(historyCommits));
        }
        var client = builder.build();

        try (var pool = Executors.newSingleThreadExecutor()) {
            var errorFuture = new CompletableFuture<Throwable>();
            try {
                invoke(entrypoint, client, AgentRequest.of("q"),
                        blockingFailureLifecycle(blockingCallback == FailureCallback.ON_ERROR,
                                blockingCallback == FailureCallback.FAILURE_CLOSE, entered, release, errorCount,
                                closeCount, closedLatch, null),
                        pool, completedSuccessfully, errorFuture);

                assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
                // 关键断言：锁空闲时 onError/close 阻塞，释放 latch 前调用方必须已收到超时错误，且无成功结果。
                Throwable delivered = errorFuture.get(700, TimeUnit.MILLISECONDS);
                assertThat(delivered).isInstanceOf(AgentExecutionException.class)
                    .hasCauseInstanceOf(TimeoutException.class);
                assertThat(completedSuccessfully).isFalse();
            }
            finally {
                release.countDown();
            }

            assertThat(closedLatch.await(2, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(100);

            assertThat(errorCount).hasValue(1);
            assertThat(closeCount).hasValue(1);
            assertThat(historyCommits).hasValue(0);
            assertThat(completedSuccessfully).isFalse();
            assertThat(outcomes).containsExactly(AgentExecutionMetrics.Outcome.TIMED_OUT);
        }
    }

    /**
     * F4（新增）：普通模型异常后的准备资源关闭、onTermination 或生命周期 onError/close 阻塞时，必须受 executionTimeout
     * 约束且保持唯一 FAILED 终态。
     */
    @ParameterizedTest
    @MethodSource("businessFailureCleanups")
    void businessFailureCleanupRespectsExecutionTimeoutAcrossEntrypoints(Entrypoint entrypoint,
            FailureCleanupHook blockingHook) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var cleanupDone = new CountDownLatch(1);
        var closedLatch = new CountDownLatch(1);
        var resourceCloseCount = new AtomicInteger();
        var terminationCount = new AtomicInteger();
        var errorCount = new AtomicInteger();
        var closeCount = new AtomicInteger();
        var historyCommits = new AtomicInteger();
        var completedSuccessfully = new AtomicBoolean();
        var outcomes = new CopyOnWriteArrayList<AgentExecutionMetrics.Outcome>();

        var failingModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                throw new IllegalStateException("model boom");
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                if (entrypoint == Entrypoint.CHAT_RESPONSE_STREAM) {
                    return Flux.concat(
                            Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("part-1"))))),
                            Flux.error(new IllegalStateException("model boom")));
                }
                return Flux.error(new IllegalStateException("model boom"));
            }
        };

        var builder = factory(Duration.ofMillis(180), m -> outcomes.add(m.outcome()))
            .builder("f4-biz-" + entrypoint + "-" + blockingHook, ChatClient.builder(failingModel));
        if (entrypoint == Entrypoint.ANSWER_SYNC || entrypoint == Entrypoint.ANSWER_STREAM) {
            builder.answerHistory(countingHistory(historyCommits));
        }
        var client = builder.build();

        var request = AgentRequest.builder("q").prepare((input, ctx) -> {
            ctx.register(() -> {
                resourceCloseCount.incrementAndGet();
                if (blockingHook == FailureCleanupHook.RESOURCE_CLOSE) {
                    entered.countDown();
                    awaitUninterruptibly(release);
                }
                cleanupDone.countDown();
            });
            ctx.onTermination(() -> {
                terminationCount.incrementAndGet();
                if (blockingHook == FailureCleanupHook.ON_TERMINATION) {
                    entered.countDown();
                    awaitUninterruptibly(release);
                    cleanupDone.countDown();
                }
            });
            return AgentPreparationResult.builder().build();
        }).build();

        try (var pool = Executors.newSingleThreadExecutor()) {
            var errorFuture = new CompletableFuture<Throwable>();
            try {
                invoke(entrypoint, client, request,
                        blockingFailureLifecycle(blockingHook == FailureCleanupHook.ON_ERROR,
                                blockingHook == FailureCleanupHook.FAILURE_CLOSE, entered, release, errorCount,
                                closeCount, closedLatch, null),
                        pool, completedSuccessfully, errorFuture);

                assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
                // 关键断言：释放阻塞清理/失败回调前，调用方已在 executionTimeout 内受控结束，主异常与 FAILED 终态已确定。
                Throwable delivered = errorFuture.get(700, TimeUnit.MILLISECONDS);
                assertThat(delivered).isInstanceOf(AgentExecutionException.class)
                    .hasCauseInstanceOf(IllegalStateException.class);
                assertThat(delivered.getCause()).hasMessage("model boom");
                assertThat(delivered.getSuppressed()).anyMatch(TimeoutException.class::isInstance);
                assertThat(completedSuccessfully).isFalse();
                assertThat(outcomes).containsExactly(AgentExecutionMetrics.Outcome.FAILED);
            }
            finally {
                release.countDown();
            }

            assertThat(closedLatch.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(cleanupDone.await(2, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(100);

            assertThat(resourceCloseCount).hasValue(1);
            assertThat(terminationCount).hasValue(1);
            assertThat(errorCount).hasValue(1);
            assertThat(closeCount).hasValue(1);
            assertThat(historyCommits).hasValue(0);
            assertThat(completedSuccessfully).isFalse();
            assertThat(outcomes).containsExactly(AgentExecutionMetrics.Outcome.FAILED);
        }
    }

    /** F4 诊断边界：超期限后迟到完成的准备清理与生命周期关闭若抛错，必须记录带 executionId 的安全诊断且不泄露原始消息。 */
    @Test
    void lateCleanupAndLifecycleCloseFailuresAfterDeadlineDeliveryLogSafeDiagnostics(CapturedOutput output)
            throws Exception {
        var enteredTermination = new CountDownLatch(1);
        var releaseTermination = new CountDownLatch(1);
        var enteredClose = new CountDownLatch(1);
        var releaseClose = new CountDownLatch(1);
        var terminationDone = new CountDownLatch(1);
        var closedLatch = new CountDownLatch(1);
        var outcomes = new CopyOnWriteArrayList<AgentExecutionMetrics.Outcome>();

        ChatModel failingModel = prompt -> {
            throw new IllegalStateException("primary failure");
        };
        var client = factory(Duration.ofMillis(180), m -> outcomes.add(m.outcome()))
            .builder("f4-diagnostics", ChatClient.builder(failingModel))
            .build();

        var request = AgentRequest.builder("q").prepare((input, ctx) -> {
            ctx.onTermination(() -> {
                enteredTermination.countDown();
                try {
                    awaitUninterruptibly(releaseTermination);
                    throw new IllegalArgumentException("secret-termination-detail");
                }
                finally {
                    terminationDone.countDown();
                }
            });
            return AgentPreparationResult.builder().build();
        }).build();

        try (var pool = Executors.newSingleThreadExecutor()) {
            var errorFuture = new CompletableFuture<Throwable>();
            try {
                pool.submit(() -> {
                    try {
                        client.chatResponse(request, () -> new AgentExecutionLifecycle<>() {
                            @Override
                            public void close() {
                                enteredClose.countDown();
                                try {
                                    awaitUninterruptibly(releaseClose);
                                    throw new IllegalStateException("secret-lifecycle-close-detail");
                                }
                                finally {
                                    closedLatch.countDown();
                                }
                            }
                        });
                    }
                    catch (Throwable error) {
                        errorFuture.complete(error);
                    }
                });

                assertThat(enteredTermination.await(2, TimeUnit.SECONDS)).isTrue();
                Throwable delivered = errorFuture.get(700, TimeUnit.MILLISECONDS);
                assertThat(delivered).isInstanceOf(AgentExecutionException.class)
                    .hasCauseInstanceOf(IllegalStateException.class);
                assertThat(delivered.getSuppressed()).anyMatch(TimeoutException.class::isInstance);
                assertThat(outcomes).containsExactly(AgentExecutionMetrics.Outcome.FAILED);
                assertThat(enteredClose.await(2, TimeUnit.SECONDS)).isTrue();
            }
            finally {
                releaseTermination.countDown();
                releaseClose.countDown();
            }

            assertThat(terminationDone.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(closedLatch.await(2, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(100);

            assertThat(outcomes).containsExactly(AgentExecutionMetrics.Outcome.FAILED);
            assertThat(output.getOut()).contains("agent.preparation.cleanup.failed")
                .contains("errorType=java.lang.IllegalArgumentException")
                .contains("agent.lifecycle.close.failed")
                .contains("errorType=java.lang.IllegalStateException")
                .doesNotContain("secret-termination-detail")
                .doesNotContain("secret-lifecycle-close-detail");
        }
    }

    private static <T> void invoke(Entrypoint entrypoint, AgentClient client, AgentRequest request,
            Supplier<AgentExecutionLifecycle<T>> lifecycle, java.util.concurrent.ExecutorService pool,
            AtomicBoolean completedSuccessfully, CompletableFuture<Throwable> errorFuture) {
        switch (entrypoint) {
            case ANSWER_SYNC -> pool.submit(() -> {
                try {
                    @SuppressWarnings("unchecked")
                    var lc = (Supplier<AgentExecutionLifecycle<AgentClient.Answer>>) (Supplier<?>) lifecycle;
                    client.answer(request, lc);
                    completedSuccessfully.set(true);
                    errorFuture.complete(null);
                }
                catch (Throwable error) {
                    errorFuture.complete(error);
                }
            });
            case ENTITY -> pool.submit(() -> {
                try {
                    @SuppressWarnings("unchecked")
                    var lc = (Supplier<AgentExecutionLifecycle<StructuredReport>>) (Supplier<?>) lifecycle;
                    client.entity(request, StructuredReport.class, lc);
                    completedSuccessfully.set(true);
                    errorFuture.complete(null);
                }
                catch (Throwable error) {
                    errorFuture.complete(error);
                }
            });
            case CHAT_RESPONSE -> pool.submit(() -> {
                try {
                    @SuppressWarnings("unchecked")
                    var lc = (Supplier<AgentExecutionLifecycle<org.springframework.ai.chat.client.ChatClientResponse>>) (Supplier<?>) lifecycle;
                    client.chatResponse(request, lc);
                    completedSuccessfully.set(true);
                    errorFuture.complete(null);
                }
                catch (Throwable error) {
                    errorFuture.complete(error);
                }
            });
            case ANSWER_STREAM -> {
                @SuppressWarnings("unchecked")
                var lc = (Supplier<AgentExecutionLifecycle<AgentClient.Answer>>) (Supplier<?>) lifecycle;
                client.answerStream(request, lc).subscribe(event -> {
                    if (event instanceof AgentStreamEvent.Complete) {
                        completedSuccessfully.set(true);
                    }
                }, errorFuture::complete, () -> {
                    completedSuccessfully.set(true);
                    errorFuture.complete(null);
                });
            }
            case CHAT_RESPONSE_STREAM -> {
                @SuppressWarnings("unchecked")
                var lc = (Supplier<AgentExecutionLifecycle<org.springframework.ai.chat.client.ChatClientResponse>>) (Supplier<?>) lifecycle;
                client.chatResponseStream(request, lc).subscribe(item -> {
                }, errorFuture::complete, () -> {
                    completedSuccessfully.set(true);
                    errorFuture.complete(null);
                });
            }
        }
    }

    private static <T> Supplier<AgentExecutionLifecycle<T>> blockingFailureLifecycle(boolean blockOnError,
            boolean blockOnClose, CountDownLatch entered, CountDownLatch release, AtomicInteger errorCount,
            AtomicInteger closeCount, CountDownLatch closedLatch, RuntimeException closeError) {
        return () -> new AgentExecutionLifecycle<>() {
            @Override
            public void onError(Throwable error) {
                errorCount.incrementAndGet();
                if (blockOnError) {
                    entered.countDown();
                    awaitUninterruptibly(release);
                }
            }

            @Override
            public void close() {
                closeCount.incrementAndGet();
                try {
                    if (blockOnClose) {
                        entered.countDown();
                        awaitUninterruptibly(release);
                    }
                    if (closeError != null) {
                        throw closeError;
                    }
                }
                finally {
                    closedLatch.countDown();
                }
            }
        };
    }

    private static AgentAnswerHistory countingHistory(AtomicInteger historyCommits) {
        return new AgentAnswerHistory() {
            @Override
            public void validate(AgentRequest request) {
            }

            @Override
            public Session open(AgentRequest request, AgentPreparationContext control) {
                return new Session() {
                    @Override
                    public List<Message> messages() {
                        return List.of();
                    }

                    @Override
                    public void commit(AgentClient.Answer answer, AgentPreparationContext commitControl) {
                        historyCommits.incrementAndGet();
                    }
                };
            }
        };
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    latch.await();
                    return;
                }
                catch (InterruptedException ignored) {
                    interrupted = true;
                }
            }
        }
        finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

}
