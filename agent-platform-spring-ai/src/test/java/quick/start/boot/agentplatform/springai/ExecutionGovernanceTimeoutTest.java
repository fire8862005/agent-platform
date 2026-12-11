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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import quick.start.boot.agentplatform.core.ExecutionEventSink;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** F2/F3 行为回归测试：覆盖文本与原生/结构化入口在各阶段阻塞时的超时传播、取消非阻塞及终态唯一性。 */
class ExecutionGovernanceTimeoutTest {

    enum BlockingPhase {

        ON_START, ON_RESULT, PREPARE_COMPLETION, ON_COMPLETE, CLOSE_DURING_COMPLETE, TERMINATION_CLEANUP

    }

    enum NativeEntrypoint {

        ENTITY, CHAT_RESPONSE, CHAT_RESPONSE_STREAM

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

    private static ChatModel textModel(String... chunks) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage(String.join("", chunks)))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.fromArray(chunks)
                    .map(chunk -> new ChatResponse(List.of(new Generation(new AssistantMessage(chunk)))));
            }
        };
    }

    @ParameterizedTest
    @EnumSource(BlockingPhase.class)
    void textStreamTimeoutDeliversErrorWhileCallbackOrCleanupIsBlocked(BlockingPhase phase) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closedLatch = new CountDownLatch(1);
        var cleanupDone = new CountDownLatch(1);
        var errorCount = new AtomicInteger();
        var closeCount = new AtomicInteger();
        var completeCount = new AtomicInteger();
        var historyCommits = new AtomicInteger();
        var completedEvent = new AtomicBoolean();
        var errorFuture = new CompletableFuture<Throwable>();
        var outcomes = new CopyOnWriteArrayList<AgentExecutionMetrics.Outcome>();

        var history = new AgentAnswerHistory() {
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

        var client = factory(Duration.ofMillis(180), m -> outcomes.add(m.outcome()))
            .builder("text-timeout-" + phase, ChatClient.builder(textModel("hello")))
            .answerHistory(history)
            .build();

        var request = AgentRequest.builder("q").prepare((input, ctx) -> {
            if (phase == BlockingPhase.PREPARE_COMPLETION) {
                ctx.register(() -> {
                    entered.countDown();
                    awaitUninterruptibly(release);
                    cleanupDone.countDown();
                });
            }
            if (phase == BlockingPhase.TERMINATION_CLEANUP) {
                ctx.onTermination(() -> {
                    entered.countDown();
                    awaitUninterruptibly(release);
                    cleanupDone.countDown();
                });
            }
            return AgentPreparationResult.builder().build();
        }).build();

        // For TERMINATION_CLEANUP, block inside model so timeout triggers abort ->
        // onTermination blocks!
        if (phase == BlockingPhase.TERMINATION_CLEANUP) {
            var neverModel = new ChatModel() {
                @Override
                public ChatResponse call(Prompt prompt) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public Flux<ChatResponse> stream(Prompt prompt) {
                    return Flux.never();
                }
            };
            client = factory(Duration.ofMillis(180), m -> outcomes.add(m.outcome()))
                .builder("text-timeout-" + phase, ChatClient.builder(neverModel))
                .answerHistory(history)
                .build();
        }

        Supplier<AgentExecutionLifecycle<AgentClient.Answer>> lifecycle = () -> new AgentExecutionLifecycle<>() {
            private final AtomicBoolean inComplete = new AtomicBoolean();

            @Override
            public void onStart(AgentRequestContext context) {
                if (phase == BlockingPhase.ON_START) {
                    entered.countDown();
                    awaitUninterruptibly(release);
                }
            }

            @Override
            public void onResult(AgentClient.Answer result) {
                if (phase == BlockingPhase.ON_RESULT) {
                    entered.countDown();
                    awaitUninterruptibly(release);
                }
            }

            @Override
            public void onComplete() {
                completeCount.incrementAndGet();
                inComplete.set(true);
                if (phase == BlockingPhase.ON_COMPLETE) {
                    entered.countDown();
                    awaitUninterruptibly(release);
                }
            }

            @Override
            public void onError(Throwable error) {
                errorCount.incrementAndGet();
            }

            @Override
            public void close() {
                closeCount.incrementAndGet();
                try {
                    if (phase == BlockingPhase.CLOSE_DURING_COMPLETE && inComplete.get()) {
                        entered.countDown();
                        awaitUninterruptibly(release);
                    }
                }
                finally {
                    closedLatch.countDown();
                }
            }
        };

        try {
            client.answerStream(request, lifecycle).subscribe(event -> {
                if (event instanceof AgentStreamEvent.Complete) {
                    completedEvent.set(true);
                }
            }, errorFuture::complete);

            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            // 关键断言：尚未释放阻塞回调/清理前，下游必须已收到超时错误，且没有成功 Complete。
            Throwable delivered = errorFuture.get(1, TimeUnit.SECONDS);
            assertThat(delivered).isInstanceOf(AgentExecutionException.class)
                .hasCauseInstanceOf(TimeoutException.class);
            assertThat(completedEvent).isFalse();
        }
        finally {
            release.countDown();
        }

        assertThat(closedLatch.await(2, TimeUnit.SECONDS)).isTrue();
        if (phase == BlockingPhase.PREPARE_COMPLETION || phase == BlockingPhase.TERMINATION_CLEANUP) {
            assertThat(cleanupDone.await(2, TimeUnit.SECONDS)).isTrue();
        }
        Thread.sleep(100);

        assertThat(closeCount).hasValue(1);
        assertThat(errorCount).hasValue(1);
        assertThat(completedEvent).isFalse();
        assertThat(outcomes).containsExactly(AgentExecutionMetrics.Outcome.TIMED_OUT);
        if (phase == BlockingPhase.ON_START || phase == BlockingPhase.ON_RESULT
                || phase == BlockingPhase.PREPARE_COMPLETION || phase == BlockingPhase.TERMINATION_CLEANUP) {
            assertThat(historyCommits).hasValue(0);
        }
    }

    @Test
    void activeCancelReturnsPromptlyWhileOnStartIsBlockedAndSkipsLateHistoryWrite() throws Exception {
        var enteredStart = new CountDownLatch(1);
        var releaseStart = new CountDownLatch(1);
        var closedLatch = new CountDownLatch(1);
        var cancelCount = new AtomicInteger();
        var closeCount = new AtomicInteger();
        var historyOpens = new AtomicInteger();
        var historyCommits = new AtomicInteger();
        var outcomes = new CopyOnWriteArrayList<AgentExecutionMetrics.Outcome>();

        var history = new AgentAnswerHistory() {
            @Override
            public void validate(AgentRequest request) {
            }

            @Override
            public Session open(AgentRequest request, AgentPreparationContext control) {
                historyOpens.incrementAndGet();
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

        var client = factory(Duration.ofSeconds(5), m -> outcomes.add(m.outcome()))
            .builder("cancel-blocked-start", ChatClient.builder(textModel("ok")))
            .answerHistory(history)
            .build();

        try {
            var subscription = client.answerStream(AgentRequest.of("q"), () -> new AgentExecutionLifecycle<>() {
                @Override
                public void onStart(AgentRequestContext context) {
                    enteredStart.countDown();
                    awaitUninterruptibly(releaseStart);
                }

                @Override
                public void onCancel() {
                    cancelCount.incrementAndGet();
                }

                @Override
                public void close() {
                    closeCount.incrementAndGet();
                    closedLatch.countDown();
                }
            }).subscribe();

            assertThat(enteredStart.await(2, TimeUnit.SECONDS)).isTrue();
            var disposeDone = CompletableFuture.runAsync(subscription::dispose);
            disposeDone.get(300, TimeUnit.MILLISECONDS);
        }
        finally {
            releaseStart.countDown();
        }

        assertThat(closedLatch.await(2, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(100);
        assertThat(cancelCount).hasValue(1);
        assertThat(closeCount).hasValue(1);
        assertThat(historyOpens).hasValue(0);
        assertThat(historyCommits).hasValue(0);
        assertThat(outcomes).containsExactly(AgentExecutionMetrics.Outcome.CANCELLED);
    }

    @ParameterizedTest
    @EnumSource(BlockingPhase.class)
    void entityRespectsExecutionTimeoutAcrossAllPhases(BlockingPhase phase) throws Exception {
        verifySyncNativeEntrypoint(NativeEntrypoint.ENTITY, phase);
    }

    @ParameterizedTest
    @EnumSource(BlockingPhase.class)
    void chatResponseRespectsExecutionTimeoutAcrossAllPhases(BlockingPhase phase) throws Exception {
        verifySyncNativeEntrypoint(NativeEntrypoint.CHAT_RESPONSE, phase);
    }

    @ParameterizedTest
    @EnumSource(BlockingPhase.class)
    void chatResponseStreamRespectsExecutionTimeoutAcrossAllPhases(BlockingPhase phase) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closedLatch = new CountDownLatch(1);
        var cleanupDone = new CountDownLatch(1);
        var errorCount = new AtomicInteger();
        var closeCount = new AtomicInteger();
        var receivedItems = new AtomicInteger();
        var completedNormally = new AtomicBoolean();
        var errorFuture = new CompletableFuture<Throwable>();
        var outcomes = new CopyOnWriteArrayList<AgentExecutionMetrics.Outcome>();

        ChatModel model = phase == BlockingPhase.TERMINATION_CLEANUP ? new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.concat(Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("part-1"))))),
                        Flux.never());
            }
        } : textModel("part-1", "part-2");

        var client = factory(Duration.ofMillis(180), m -> outcomes.add(m.outcome()))
            .builder("stream-native-" + phase, ChatClient.builder(model))
            .build();

        var request = AgentRequest.builder("q").prepare((input, ctx) -> {
            if (phase == BlockingPhase.PREPARE_COMPLETION) {
                ctx.register(() -> {
                    entered.countDown();
                    awaitUninterruptibly(release);
                    cleanupDone.countDown();
                });
            }
            if (phase == BlockingPhase.TERMINATION_CLEANUP) {
                ctx.onTermination(() -> {
                    entered.countDown();
                    awaitUninterruptibly(release);
                    cleanupDone.countDown();
                });
            }
            return AgentPreparationResult.builder().build();
        }).build();

        Supplier<AgentExecutionLifecycle<ChatClientResponse>> lifecycle = () -> new AgentExecutionLifecycle<>() {
            private final AtomicBoolean inComplete = new AtomicBoolean();

            @Override
            public void onStart(AgentRequestContext context) {
                if (phase == BlockingPhase.ON_START) {
                    entered.countDown();
                    awaitUninterruptibly(release);
                }
            }

            @Override
            public void onResult(ChatClientResponse result) {
                if (phase == BlockingPhase.ON_RESULT && entered.getCount() > 0) {
                    entered.countDown();
                    awaitUninterruptibly(release);
                }
            }

            @Override
            public void onComplete() {
                inComplete.set(true);
                if (phase == BlockingPhase.ON_COMPLETE) {
                    entered.countDown();
                    awaitUninterruptibly(release);
                }
            }

            @Override
            public void onError(Throwable error) {
                errorCount.incrementAndGet();
            }

            @Override
            public void close() {
                closeCount.incrementAndGet();
                try {
                    if (phase == BlockingPhase.CLOSE_DURING_COMPLETE && inComplete.get()) {
                        entered.countDown();
                        awaitUninterruptibly(release);
                    }
                }
                finally {
                    closedLatch.countDown();
                }
            }
        };

        try {
            client.chatResponseStream(request, lifecycle)
                .subscribe(item -> receivedItems.incrementAndGet(), errorFuture::complete,
                        () -> completedNormally.set(true));

            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            Throwable delivered = errorFuture.get(1, TimeUnit.SECONDS);
            assertThat(delivered).isInstanceOf(AgentExecutionException.class)
                .hasCauseInstanceOf(TimeoutException.class);
            assertThat(completedNormally).isFalse();
            if (phase == BlockingPhase.PREPARE_COMPLETION || phase == BlockingPhase.ON_COMPLETE
                    || phase == BlockingPhase.CLOSE_DURING_COMPLETE) {
                assertThat(receivedItems).hasValue(2);
            }
        }
        finally {
            release.countDown();
        }

        assertThat(closedLatch.await(2, TimeUnit.SECONDS)).isTrue();
        if (phase == BlockingPhase.PREPARE_COMPLETION || phase == BlockingPhase.TERMINATION_CLEANUP) {
            assertThat(cleanupDone.await(2, TimeUnit.SECONDS)).isTrue();
        }
        Thread.sleep(100);

        assertThat(closeCount).hasValue(1);
        assertThat(errorCount).hasValue(1);
        assertThat(completedNormally).isFalse();
        assertThat(outcomes).containsExactly(AgentExecutionMetrics.Outcome.TIMED_OUT);
    }

    private static void verifySyncNativeEntrypoint(NativeEntrypoint entrypoint, BlockingPhase phase) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closedLatch = new CountDownLatch(1);
        var cleanupDone = new CountDownLatch(1);
        var errorCount = new AtomicInteger();
        var closeCount = new AtomicInteger();
        var outcomes = new CopyOnWriteArrayList<AgentExecutionMetrics.Outcome>();

        ChatModel model = phase == BlockingPhase.TERMINATION_CLEANUP ? new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                awaitUninterruptibly(release);
                return new ChatResponse(List.of(new Generation(new AssistantMessage("{\"status\":\"late\"}"))));
            }
        } : textModel("{\"status\":\"ok\"}");

        var client = factory(Duration.ofMillis(180), m -> outcomes.add(m.outcome()))
            .builder("sync-native-" + entrypoint + "-" + phase, ChatClient.builder(model))
            .build();

        var request = AgentRequest.builder("q").prepare((input, ctx) -> {
            if (phase == BlockingPhase.PREPARE_COMPLETION) {
                ctx.register(() -> {
                    entered.countDown();
                    awaitUninterruptibly(release);
                    cleanupDone.countDown();
                });
            }
            if (phase == BlockingPhase.TERMINATION_CLEANUP) {
                ctx.onTermination(() -> {
                    entered.countDown();
                    awaitUninterruptibly(release);
                    cleanupDone.countDown();
                });
            }
            return AgentPreparationResult.builder().build();
        }).build();

        try (var pool = Executors.newSingleThreadExecutor()) {
            var outcomeFuture = new CompletableFuture<Object>();
            try {
                pool.submit(() -> {
                    try {
                        Object result = switch (entrypoint) {
                            case ENTITY -> client.entity(request, StructuredReport.class,
                                    blockingLifecycle(phase, entered, release, errorCount, closeCount, closedLatch));
                            case CHAT_RESPONSE -> client.chatResponse(request,
                                    blockingLifecycle(phase, entered, release, errorCount, closeCount, closedLatch));
                            case CHAT_RESPONSE_STREAM -> throw new AssertionError();
                        };
                        outcomeFuture.complete(result);
                    }
                    catch (Throwable error) {
                        outcomeFuture.completeExceptionally(error);
                    }
                });

                assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
                Throwable delivered = outcomeFuture.handle((val, err) -> err).get(1, TimeUnit.SECONDS);
                assertThat(delivered).isInstanceOf(AgentExecutionException.class)
                    .hasCauseInstanceOf(TimeoutException.class);
            }
            finally {
                release.countDown();
            }

            assertThat(closedLatch.await(2, TimeUnit.SECONDS)).isTrue();
            if (phase == BlockingPhase.PREPARE_COMPLETION || phase == BlockingPhase.TERMINATION_CLEANUP) {
                assertThat(cleanupDone.await(2, TimeUnit.SECONDS)).isTrue();
            }
            Thread.sleep(100);

            assertThat(closeCount).hasValue(1);
            assertThat(errorCount).hasValue(1);
            assertThat(outcomes).containsExactly(AgentExecutionMetrics.Outcome.TIMED_OUT);
        }
    }

    private static <T> Supplier<AgentExecutionLifecycle<T>> blockingLifecycle(BlockingPhase phase,
            CountDownLatch entered, CountDownLatch release, AtomicInteger errorCount, AtomicInteger closeCount,
            CountDownLatch closedLatch) {
        return () -> new AgentExecutionLifecycle<>() {
            private final AtomicBoolean inComplete = new AtomicBoolean();

            @Override
            public void onStart(AgentRequestContext context) {
                if (phase == BlockingPhase.ON_START) {
                    entered.countDown();
                    awaitUninterruptibly(release);
                }
            }

            @Override
            public void onResult(T result) {
                if (phase == BlockingPhase.ON_RESULT) {
                    entered.countDown();
                    awaitUninterruptibly(release);
                }
            }

            @Override
            public void onComplete() {
                inComplete.set(true);
                if (phase == BlockingPhase.ON_COMPLETE) {
                    entered.countDown();
                    awaitUninterruptibly(release);
                }
            }

            @Override
            public void onError(Throwable error) {
                errorCount.incrementAndGet();
            }

            @Override
            public void close() {
                closeCount.incrementAndGet();
                try {
                    if (phase == BlockingPhase.CLOSE_DURING_COMPLETE && inComplete.get()) {
                        entered.countDown();
                        awaitUninterruptibly(release);
                    }
                }
                finally {
                    closedLatch.countDown();
                }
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
