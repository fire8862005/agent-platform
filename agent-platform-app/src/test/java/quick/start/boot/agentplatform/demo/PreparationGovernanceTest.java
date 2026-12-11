package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.model.ChatModel;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PreparationGovernanceTest {

    private final ChatModel model = TestChatModels.create();

    private AgentClient client(Duration deadline) {
        var properties = new AgentProperties(2000, 32000, "", deadline, Duration.ofSeconds(5), Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        var client = new AgentClientFactory(executor, properties).builder("isolated", ChatClient.builder(model))
            .toolResolver(ignored -> List.of())
            .evidencePolicy(new EvidencePolicy())
            .build();
        clearInvocations(model);
        return client;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        }
        catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
    }

    // 故意模拟不响应中断的应用回调，取消必须先关闭资源，再等待它退出。
    private static void awaitIgnoringInterrupts(CountDownLatch latch) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        boolean interrupted = false;
        try {
            while (latch.getCount() != 0 && System.nanoTime() < end) {
                try {
                    latch.await(100, TimeUnit.MILLISECONDS);
                }
                catch (InterruptedException ignored) {
                    interrupted = true;
                }
            }
            assertThat(latch.getCount()).isZero();
        }
        finally {
            if (interrupted)
                Thread.currentThread().interrupt();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void blockedPreparedCallbackCannotPreventCancellationOrDeadlineFromClosingResources(boolean timeout) {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var resourcesClosed = new CountDownLatch(1);
        var lifecycleClosed = new CountDownLatch(1);
        var terminal = new CountDownLatch(1);
        var terminationNotified = new CountDownLatch(1);
        var closeCount = new AtomicInteger();
        var notifications = new AtomicInteger();
        var callbackActive = new AtomicBoolean();
        var configured = new AtomicInteger();
        var error = new AtomicReference<Throwable>();
        var request = AgentRequest.builder("question").prepare((input, context) -> {
            context.register(() -> {
                closeCount.incrementAndGet();
                resourcesClosed.countDown();
            });
            context.onTermination(() -> {
                notifications.incrementAndGet();
                terminationNotified.countDown();
            });
            return AgentPreparationResult.empty();
        }).configure(prompt -> configured.incrementAndGet()).build();
        var subscription = client(timeout ? Duration.ofSeconds(1) : Duration.ofSeconds(8))
            .chatResponseStream(request, () -> new AgentExecutionLifecycle<ChatClientResponse>() {
                public void onPrepared(AgentPreparationResult result, AgentPreparationContext context) {
                    callbackActive.set(true);
                    entered.countDown();
                    awaitIgnoringInterrupts(release);
                    callbackActive.set(false);
                }

                public void close() {
                    assertThat(callbackActive).isFalse();
                    lifecycleClosed.countDown();
                }
            })
            .subscribe(ignored -> fail("no model result"), failure -> {
                error.set(failure);
                terminal.countDown();
            });
        try {
            await(entered);
            if (!timeout)
                subscription.dispose();
            await(resourcesClosed);
            await(terminationNotified);
            assertThat(callbackActive).isTrue();
            assertThat(lifecycleClosed.getCount()).isEqualTo(1);
            assertThat(configured).hasValue(0);
            assertThat(notifications).hasValue(1);
            release.countDown();
            await(lifecycleClosed);
            if (timeout) {
                await(terminal);
                assertThat(error.get()).hasStackTraceContaining("TimeoutException");
            }
            assertThat(closeCount).hasValue(1);
            verifyNoInteractions(model);
        }
        finally {
            release.countDown();
            subscription.dispose();
        }
    }

    @Test
    void partialPreparationFailureClosesEveryResourceAndKeepsThePrimaryError() {
        var closes = new AtomicInteger();
        var prepared = new AtomicInteger();
        var primary = new IllegalArgumentException("preparation failed");
        var request = AgentRequest.builder("question").prepare((input, context) -> {
            context.register(() -> {
                closes.incrementAndGet();
                throw new IllegalStateException("close failed");
            });
            context.register(closes::incrementAndGet);
            throw primary;
        }).build();
        assertThatThrownBy(
                () -> client(Duration.ofSeconds(5)).chatResponse(request, () -> new AgentExecutionLifecycle<>() {
                    public void onPrepared(AgentPreparationResult result, AgentPreparationContext context) {
                        prepared.incrementAndGet();
                    }
                }))
            .hasRootCause(primary);
        assertThat(primary.getSuppressed()).extracting(Throwable::getMessage).containsExactly("close failed");
        assertThat(closes).hasValue(2);
        assertThat(prepared).hasValue(0);
        verifyNoInteractions(model);
    }

    @Test
    void cancellationDuringFactoryClosesTheLateObjectWithoutStartingIt() {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closed = new CountDownLatch(1);
        var starts = new AtomicInteger();
        var closeCount = new AtomicInteger();
        var request = AgentRequest.of("question");
        var subscription = client(Duration.ofSeconds(5)).chatResponseStream(request, () -> {
            entered.countDown();
            awaitIgnoringInterrupts(release);
            return new AgentExecutionLifecycle<>() {
                public void onStart(AgentRequestContext context) {
                    starts.incrementAndGet();
                }

                public void close() {
                    closeCount.incrementAndGet();
                    closed.countDown();
                }
            };
        }).subscribe(ignored -> {
        }, ignored -> {
        });
        try {
            await(entered);
            subscription.dispose();
            release.countDown();
            await(closed);
            assertThat(starts).hasValue(0);
            assertThat(closeCount).hasValue(1);
            verifyNoInteractions(model);
        }
        finally {
            release.countDown();
            subscription.dispose();
        }
    }

    @Test
    void cancellationClosesLateRegistrationsAndDisablesLateHandoff() {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var done = new CountDownLatch(1);
        var closed = new AtomicInteger();
        var notified = new AtomicInteger();
        var configured = new AtomicInteger();
        var request = AgentRequest.builder("question").prepare((input, context) -> {
            entered.countDown();
            awaitIgnoringInterrupts(release);
            context.register(closed::incrementAndGet);
            context.onTermination(notified::incrementAndGet);
            done.countDown();
            return AgentPreparationResult.empty();
        }).configure(prompt -> configured.incrementAndGet()).build();
        var subscription = client(Duration.ofSeconds(5)).chatResponseStream(request).subscribe(ignored -> {
        }, ignored -> {
        });
        try {
            await(entered);
            subscription.dispose();
            release.countDown();
            await(done);
            assertThat(closed).hasValue(1);
            assertThat(notified).hasValue(1);
            assertThat(configured).hasValue(0);
            verifyNoInteractions(model);
        }
        finally {
            release.countDown();
            subscription.dispose();
        }
    }

    @Test
    void preparedFailureSkipsModelAndNormalCompletionClosesWithoutTerminationNotification() {
        var configured = new AtomicInteger();
        var closed = new AtomicInteger();
        var notified = new AtomicInteger();
        var request = AgentRequest.builder("question").prepare((input, context) -> {
            context.register(closed::incrementAndGet);
            context.onTermination(notified::incrementAndGet);
            return AgentPreparationResult.empty();
        }).configure(prompt -> configured.incrementAndGet()).build();
        assertThatThrownBy(
                () -> client(Duration.ofSeconds(5)).chatResponse(request, () -> new AgentExecutionLifecycle<>() {
                    public void onPrepared(AgentPreparationResult result, AgentPreparationContext context) {
                        throw new IllegalArgumentException("prepared callback failed");
                    }
                }))
            .hasRootCauseMessage("prepared callback failed");
        assertThat(configured).hasValue(0);
        assertThat(closed).hasValue(1);
        assertThat(notified).hasValue(1);
        verifyNoInteractions(model);

        var response = new org.springframework.ai.chat.model.ChatResponse(
                List.of(new org.springframework.ai.chat.model.Generation(
                        new org.springframework.ai.chat.messages.AssistantMessage("answer"))));
        when(model.stream(any(org.springframework.ai.chat.prompt.Prompt.class))).thenReturn(Flux.just(response));
        var contexts = new CopyOnWriteArrayList<AgentPreparationContext>();
        AutoCloseable resource = closed::incrementAndGet;
        var stream = client(Duration.ofSeconds(5))
            .chatResponseStream(AgentRequest.builder("question").prepare((input, context) -> {
                contexts.add(context);
                // 重复登记同一资源的两个句柄不能造成重复 close。
                context.register(resource);
                context.register(resource);
                context.onTermination(notified::incrementAndGet);
                return AgentPreparationResult.empty();
            }).build());
        stream.blockLast();
        stream.blockLast();
        assertThat(closed).hasValue(3);
        assertThat(notified).hasValue(1);
        assertThat(contexts).hasSize(2).doesNotHaveDuplicates();
    }

    @Test
    void resourceCloseFailureIsReportedAsFailureBeforeLifecycleCompletion() {
        when(model.stream(any(org.springframework.ai.chat.prompt.Prompt.class))).thenReturn(Flux.just(
                new org.springframework.ai.chat.model.ChatResponse(List.of(new org.springframework.ai.chat.model.Generation(
                        new org.springframework.ai.chat.messages.AssistantMessage("answer"))))));
        var resourceClosed = new AtomicInteger();
        var terminationNotified = new AtomicInteger();
        var completed = new AtomicInteger();
        var failed = new AtomicInteger();
        var closed = new AtomicInteger();
        var request = AgentRequest.builder("question").prepare((input, context) -> {
            context.register(() -> {
                resourceClosed.incrementAndGet();
                throw new IllegalStateException("resource close failed");
            });
            context.onTermination(terminationNotified::incrementAndGet);
            return AgentPreparationResult.empty();
        }).build();

        assertThatThrownBy(() -> client(Duration.ofSeconds(5)).chatResponseStream(request,
                () -> new AgentExecutionLifecycle<ChatClientResponse>() {
                    public void onComplete() {
                        completed.incrementAndGet();
                    }

                    public void onError(Throwable error) {
                        failed.incrementAndGet();
                    }

                    public void close() {
                        closed.incrementAndGet();
                    }
                }).blockLast()).hasRootCauseMessage("resource close failed");

        assertThat(resourceClosed).hasValue(1);
        assertThat(terminationNotified).hasValue(1);
        assertThat(completed).hasValue(0);
        assertThat(failed).hasValue(1);
        assertThat(closed).hasValue(1);
    }

    @Test
    void lifecycleCompletionFailureStillNotifiesPreparationTermination() {
        when(model.stream(any(org.springframework.ai.chat.prompt.Prompt.class))).thenReturn(Flux.just(
                new org.springframework.ai.chat.model.ChatResponse(List.of(new org.springframework.ai.chat.model.Generation(
                        new org.springframework.ai.chat.messages.AssistantMessage("answer"))))));
        var resourceClosed = new AtomicInteger();
        var terminationNotified = new AtomicInteger();
        var completed = new AtomicInteger();
        var failed = new AtomicInteger();
        var request = AgentRequest.builder("question").prepare((input, context) -> {
            context.register(resourceClosed::incrementAndGet);
            context.onTermination(terminationNotified::incrementAndGet);
            return AgentPreparationResult.empty();
        }).build();

        assertThatThrownBy(() -> client(Duration.ofSeconds(5)).chatResponseStream(request,
                () -> new AgentExecutionLifecycle<ChatClientResponse>() {
                    public void onComplete() {
                        completed.incrementAndGet();
                        throw new IllegalStateException("completion callback failed");
                    }

                    public void onError(Throwable error) {
                        failed.incrementAndGet();
                    }
                }).blockLast()).hasRootCauseMessage("completion callback failed");

        assertThat(resourceClosed).hasValue(1);
        assertThat(terminationNotified).hasValue(1);
        assertThat(completed).hasValue(1);
        assertThat(failed).hasValue(1);
    }

    @Test
    void synchronousPreparationDoesNotUseTheStreamIdleLimit() throws Exception {
        var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofMillis(30),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        var client = new AgentClientFactory(executor, properties).builder("isolated", ChatClient.builder(model))
            .toolResolver(ignored -> List.of())
            .evidencePolicy(new EvidencePolicy())
            .build();
        when(model.call(any(org.springframework.ai.chat.prompt.Prompt.class)))
            .thenReturn(new org.springframework.ai.chat.model.ChatResponse(
                    List.of(new org.springframework.ai.chat.model.Generation(
                            new org.springframework.ai.chat.messages.AssistantMessage("answer")))));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var worker = Executors.newSingleThreadExecutor()) {
            var result = worker
                .submit(() -> client.chatResponse(AgentRequest.builder("question").prepare((input, context) -> {
                    entered.countDown();
                    await(release);
                    return AgentPreparationResult.empty();
                }).build()));
            try {
                await(entered);
                assertThatThrownBy(() -> result.get(100, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                release.countDown();
                assertThat(result.get(3, TimeUnit.SECONDS).chatResponse().getResult().getOutput().getText())
                    .isEqualTo("answer");
            }
            finally {
                release.countDown();
            }
        }
    }

}
