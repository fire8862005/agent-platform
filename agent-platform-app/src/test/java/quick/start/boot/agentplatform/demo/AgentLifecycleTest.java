package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import static org.assertj.core.api.Assertions.*;

class AgentLifecycleTest {

    private final AgentProperties properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5),
            Duration.ofSeconds(2), Duration.ofSeconds(2));

    private AgentRequestExecutor executor(AgentProperties settings) {
        return new AgentRequestExecutor(request -> List.of(), new ObjectMapper(), settings, ObservationRegistry.NOOP);
    }

    @Test
    void nativeStructuredResultsAndEmptyStreamsNeedNoDatabaseOrMemory() {
        var events = new CopyOnWriteArrayList<String>();
        var executor = executor(properties);
        var result = executor.call(context -> List.of(1, 2), () -> new AgentExecutionLifecycle<List<Integer>>() {
            public void onStart(AgentRequestContext context) {
                events.add("start");
            }

            public void onResult(List<Integer> value) {
                events.add("result:" + value.size());
            }

            public void onComplete() {
                events.add("complete");
            }

            public void close() {
                events.add("close");
            }
        });
        assertThat(result).containsExactly(1, 2);
        assertThat(events).containsExactly("start", "result:2", "complete", "close");
        events.clear();
        StepVerifier.create(executor.<String>stream(context -> Flux.empty(), () -> new AgentExecutionLifecycle<>() {
            public void onComplete() {
                events.add("complete");
            }

            public void close() {
                events.add("close");
            }
        })).verifyComplete();
        assertThat(events).containsExactly("complete", "close");
    }

    @Test
    void eachSubscriptionOwnsItsLifecycleAndCancelCleanup() throws Exception {
        var ids = new CopyOnWriteArrayList<String>();
        var created = new AtomicInteger();
        var cancelled = new AtomicInteger();
        var closed = new CountDownLatch(2);
        var ready = new java.util.concurrent.Semaphore(0);
        var stream = executor(properties).<String>stream(context -> Flux.never(), () -> {
            created.incrementAndGet();
            return new AgentExecutionLifecycle<>() {
                public void onStart(AgentRequestContext context) {
                    ids.add(context.executionId());
                    ready.release();
                }

                public void onCancel() {
                    cancelled.incrementAndGet();
                }

                public void close() {
                    closed.countDown();
                }
            };
        });
        assertThat(created).hasValue(0);
        for (int index = 0; index < 2; index++) {
            var subscription = stream.subscribe();
            assertThat(ready.tryAcquire(5, TimeUnit.SECONDS)).isTrue();
            subscription.dispose();
        }
        assertThat(closed.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(created).hasValue(2);
        assertThat(cancelled).hasValue(2);
        assertThat(ids).hasSize(2).doesNotHaveDuplicates();
    }

    @Test
    void partialStartFailureStillClosesAndNeverRunsOperation() {
        var calls = new AtomicInteger();
        var closed = new AtomicInteger();
        var rejected = new IllegalStateException("rejected");
        assertThatThrownBy(() -> executor(properties).call(context -> calls.incrementAndGet(),
                () -> new AgentExecutionLifecycle<Integer>() {
                    public void onStart(AgentRequestContext context) {
                        throw rejected;
                    }

                    public void close() {
                        closed.incrementAndGet();
                    }
                }))
            .isInstanceOf(AgentExecutionException.class)
            .hasCause(rejected);
        assertThat(calls).hasValue(0);
        assertThat(closed).hasValue(1);
    }

    @Test
    void resultCommitFailureIsNotPublishedAndSecondaryFailuresAreSuppressed() {
        var commit = new IllegalStateException("commit failed");
        var secondary = new IllegalArgumentException("record failure");
        var failure = new AtomicReference<Throwable>();
        var closed = new AtomicInteger();
        StepVerifier.create(executor(properties).stream(context -> Flux.just("answer"),
                () -> new AgentExecutionLifecycle<String>() {
                    public void onResult(String value) {
                        throw commit;
                    }

                    public void onError(Throwable error) {
                        failure.set(error);
                        throw secondary;
                    }

                    public void close() {
                        closed.incrementAndGet();
                    }
                }))
            .expectErrorSatisfies(error -> {
                assertThat(error).isInstanceOf(AgentExecutionException.class)
                    .hasCause(commit)
                    .hasSuppressedException(secondary);
                assertThat(error).isSameAs(failure.get());
            })
            .verify(Duration.ofSeconds(5));
        assertThat(failure.get()).hasCause(commit).hasSuppressedException(secondary);
        assertThat(closed).hasValue(1);
    }

    @Test
    void timeoutReportsErrorAndClosesWithoutCallingResultOrCancel() throws Exception {
        var settings = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofMillis(100),
                Duration.ofMillis(100));
        var events = new CopyOnWriteArrayList<String>();
        var closedLatch = new CountDownLatch(1);
        StepVerifier
            .create(executor(settings).<String>stream(context -> Flux.never(), () -> new AgentExecutionLifecycle<>() {
                public void onResult(String value) {
                    events.add("result");
                }

                public void onError(Throwable error) {
                    events.add("error");
                }

                public void onCancel() {
                    events.add("cancel");
                }

                public void close() {
                    events.add("close");
                    closedLatch.countDown();
                }
            }))
            .expectErrorSatisfies(
                    error -> assertThat(error).hasRootCauseInstanceOf(java.util.concurrent.TimeoutException.class))
            .verify(Duration.ofSeconds(5));
        assertThat(closedLatch.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(events).containsExactly("error", "close");
    }

    @Test
    void streamingStartFailureAndCancellationFailureStillCloseResources() throws Exception {
        var closes = new AtomicInteger();
        StepVerifier
            .create(executor(properties).<String>stream(context -> Flux.error(new AssertionError("must not run")),
                    () -> new AgentExecutionLifecycle<>() {
                        public void onStart(AgentRequestContext context) {
                            throw new IllegalStateException("start failed");
                        }

                        public void close() {
                            closes.incrementAndGet();
                        }
                    }))
            .expectErrorSatisfies(error -> assertThat(error).hasRootCauseMessage("start failed"))
            .verify(Duration.ofSeconds(5));
        assertThat(closes).hasValue(1);
        var entered = new CountDownLatch(1);
        var cleaned = new CountDownLatch(1);
        var subscription = executor(properties)
            .<String>stream(context -> Flux.never(), () -> new AgentExecutionLifecycle<>() {
                public void onStart(AgentRequestContext context) {
                    entered.countDown();
                }

                public void onCancel() {
                    throw new IllegalStateException("cancel failed");
                }

                public void close() {
                    cleaned.countDown();
                }
            })
            .subscribe();
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        subscription.dispose();
        assertThat(cleaned.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void totalDeadlineStillAppliesWhenNativeStreamKeepsProducingValues() throws Exception {
        var settings = new AgentProperties(2000, 32000, "", Duration.ofMillis(250), Duration.ofSeconds(1),
                Duration.ofSeconds(1));
        var closed = new AtomicInteger();
        var closedLatch = new CountDownLatch(1);
        StepVerifier.create(executor(settings).stream(context -> Flux.interval(Duration.ofMillis(25)),
                () -> new AgentExecutionLifecycle<Long>() {
                    public void close() {
                        closed.incrementAndGet();
                        closedLatch.countDown();
                    }
                }))
            .thenConsumeWhile(value -> value >= 0)
            .expectErrorSatisfies(
                    error -> assertThat(error).hasRootCauseInstanceOf(java.util.concurrent.TimeoutException.class))
            .verify(Duration.ofSeconds(5));
        assertThat(closedLatch.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(closed).hasValue(1);
    }

    @Test
    void syncTimeoutCannotCommitLateResults() throws Exception {
        var settings = new AgentProperties(2000, 32000, "", Duration.ofMillis(100), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var finished = new CountDownLatch(1);
        var closedLatch = new CountDownLatch(1);
        var events = new CopyOnWriteArrayList<String>();
        assertThatThrownBy(() -> executor(settings).call(context -> {
            try {
                new CountDownLatch(1).await();
            }
            catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
            finally {
                finished.countDown();
            }
            return "late";
        }, () -> new AgentExecutionLifecycle<String>() {
            public void onResult(String value) {
                events.add("result");
            }

            public void onError(Throwable error) {
                events.add("error");
            }

            public void close() {
                events.add("close");
                closedLatch.countDown();
            }
        })).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(java.util.concurrent.TimeoutException.class);
        assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(closedLatch.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(events).containsExactly("error", "close");
    }

}
