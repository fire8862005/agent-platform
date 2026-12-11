package quick.start.boot.agentplatform.springai;

import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import quick.start.boot.agentplatform.core.EvidenceTrace;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 步骤 3 执行器终结时序与自动历史窄扩展测试（覆盖 R3/R4/R7/R8 关键风险）。 */
class AgentAnswerHistoryTest {

    private static AgentClientFactory factory(Duration execTimeout, Duration idleTimeout,
            AgentExecutionMetrics metrics) {
        var properties = new AgentProperties(2000, 32000, "", execTimeout, idleTimeout, Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP, quick.start.boot.agentplatform.core.ExecutionEventSink.NOOP,
                AgentExecutionLimits.DEFAULT, ToolResultPolicy.DEFAULT, metrics);
        return new AgentClientFactory(executor, properties);
    }

    private static ChatModel simpleModel(String reply) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage(reply))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.just(call(prompt));
            }
        };
    }

    @Test
    void streamTerminalOrderCommitsBeforeOnCompleteAndDeliversCompleteLast() {
        var timeline = new CopyOnWriteArrayList<String>();
        var outcomes = new CopyOnWriteArrayList<AgentExecutionMetrics.Outcome>();
        var history = new AgentAnswerHistory() {
            @Override
            public void validate(AgentRequest request) {
                if (request.turnId() == null) {
                    throw new IllegalArgumentException("turnId required");
                }
            }

            @Override
            public Session open(AgentRequest request, AgentPreparationContext control) {
                timeline.add("history-open");
                return new Session() {
                    @Override
                    public List<Message> messages() {
                        return List.of(new UserMessage("prev-q"), new AssistantMessage("prev-a"));
                    }

                    @Override
                    public void commit(AgentClient.Answer answer, AgentPreparationContext commitControl) {
                        timeline.add("history-commit:" + answer.answer());
                    }
                };
            }
        };
        var model = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                assertThat(prompt.getInstructions()).extracting(Message::getText)
                    .containsExactly("prev-q", "prev-a", "extra-msg", "prepared-q");
                return new ChatResponse(List.of(new Generation(new AssistantMessage("final-a"))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.just(call(prompt));
            }
        };
        var client = factory(Duration.ofSeconds(5), Duration.ofSeconds(5), m -> {
            timeline.add("metrics:" + m.outcome());
            outcomes.add(m.outcome());
        }).builder("ordered", ChatClient.builder(model)).answerHistory(history).build();

        var request = AgentRequest.builder("original-q")
            .turnId(UUID.randomUUID())
            .configure(spec -> spec.messages(new UserMessage("extra-msg")))
            .prepare((input, ctx) -> {
                ctx.register(() -> timeline.add("prepare-close"));
                return AgentPreparationResult.builder().user(new UserMessage("prepared-q")).build();
            })
            .build();

        var events = client.answerStream(request, () -> new AgentExecutionLifecycle<>() {
            @Override
            public void onStart(AgentRequestContext context) {
                timeline.add("start");
            }

            @Override
            public void onPrepared(AgentPreparationResult result, AgentPreparationContext context) {
                timeline.add("prepared");
            }

            @Override
            public void onResult(AgentClient.Answer result) {
                timeline.add("result:" + result.answer());
            }

            @Override
            public void onComplete() {
                timeline.add("complete");
            }

            @Override
            public void close() {
                timeline.add("close");
            }
        }).doOnNext(event -> {
            if (event instanceof AgentStreamEvent.Complete) {
                timeline.add("delivered-complete");
            }
        }).collectList().block(Duration.ofSeconds(5));

        assertThat(events).last().isInstanceOf(AgentStreamEvent.Complete.class);
        assertThat(timeline).containsExactly("start", "history-open", "prepared", "result:final-a", "prepare-close",
                "history-commit:final-a", "complete", "close", "metrics:SUCCEEDED", "delivered-complete");
        assertThat(outcomes).containsExactly(AgentExecutionMetrics.Outcome.SUCCEEDED);
    }

    @Test
    void commitFailureSkipsOnCompleteRecordsFailedAndDoesNotDeliverComplete() {
        var callbacks = new CopyOnWriteArrayList<String>();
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
                        throw new IllegalStateException("cas conflict");
                    }
                };
            }
        };
        var client = factory(Duration.ofSeconds(5), Duration.ofSeconds(5), m -> outcomes.add(m.outcome()))
            .builder("commit-fail", ChatClient.builder(simpleModel("ok")))
            .answerHistory(history)
            .build();

        var seen = new CopyOnWriteArrayList<AgentStreamEvent>();
        assertThatThrownBy(() -> client.answerStream(AgentRequest.of("q"), () -> new AgentExecutionLifecycle<>() {
            @Override
            public void onComplete() {
                callbacks.add("complete");
            }

            @Override
            public void onError(Throwable error) {
                callbacks.add("error");
            }

            @Override
            public void close() {
                callbacks.add("close");
            }
        }).doOnNext(seen::add).blockLast(Duration.ofSeconds(5))).hasRootCauseMessage("cas conflict");

        assertThat(seen).hasSize(2);
        assertThat(seen.get(0)).isInstanceOf(AgentStreamEvent.Start.class);
        assertThat(seen.get(1)).isInstanceOf(AgentStreamEvent.Delta.class);
        assertThat(callbacks).containsExactly("error", "close");
        assertThat(outcomes).containsExactly(AgentExecutionMetrics.Outcome.FAILED);
    }

    @Test
    void onCompleteFailureAfterCommitKeepsCommittedHistoryAndClosesOnce() {
        var committed = new AtomicInteger();
        var closes = new AtomicInteger();
        var errors = new AtomicInteger();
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
                        committed.incrementAndGet();
                    }
                };
            }
        };
        var client = factory(Duration.ofSeconds(5), Duration.ofSeconds(5), m -> outcomes.add(m.outcome()))
            .builder("on-complete-fail", ChatClient.builder(simpleModel("ok")))
            .answerHistory(history)
            .build();

        assertThatThrownBy(() -> client.answer(AgentRequest.of("q"), () -> new AgentExecutionLifecycle<>() {
            @Override
            public void onComplete() {
                throw new IllegalStateException("hook failed");
            }

            @Override
            public void onError(Throwable error) {
                errors.incrementAndGet();
            }

            @Override
            public void close() {
                closes.incrementAndGet();
            }
        })).hasRootCauseMessage("hook failed");

        assertThat(committed).hasValue(1);
        assertThat(errors).hasValue(1);
        assertThat(closes).hasValue(1);
        assertThat(outcomes).containsExactly(AgentExecutionMetrics.Outcome.FAILED);
    }

    @Test
    void slowCommitRespectsExecutionTimeoutAsTimedOutNotCancelledAndIgnoresStreamIdleTimeout() throws Exception {
        var release = new CountDownLatch(1);
        var enteredCommit = new CountDownLatch(1);
        var outcomes = new CopyOnWriteArrayList<AgentExecutionMetrics.Outcome>();
        var slowHistory = new AgentAnswerHistory() {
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
                        enteredCommit.countDown();
                        try {
                            release.await(2, TimeUnit.SECONDS);
                        }
                        catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                    }
                };
            }
        };
        // 1) executionTimeout expires during slow commit -> TIMED_OUT (never CANCELLED)
        var timedOutClient = factory(Duration.ofMillis(120), Duration.ofSeconds(5), m -> outcomes.add(m.outcome()))
            .builder("commit-timeout", ChatClient.builder(simpleModel("ok")))
            .answerHistory(slowHistory)
            .build();
        var seenTimeout = new CopyOnWriteArrayList<AgentStreamEvent>();
        assertThatThrownBy(() -> timedOutClient.answerStream(AgentRequest.of("q"))
            .doOnNext(seenTimeout::add)
            .blockLast(Duration.ofSeconds(5))).isInstanceOf(AgentExecutionException.class)
            .hasCauseInstanceOf(java.util.concurrent.TimeoutException.class);
        assertThat(seenTimeout).hasSize(2).noneMatch(AgentStreamEvent.Complete.class::isInstance);
        assertThat(enteredCommit.await(1, TimeUnit.SECONDS)).isTrue();
        release.countDown();
        assertThat(outcomes).containsExactly(AgentExecutionMetrics.Outcome.TIMED_OUT);

        // 2) streamIdleTimeout shorter than commit duration does NOT fail finalize phase
        var fastCommitOutcomes = new CopyOnWriteArrayList<AgentExecutionMetrics.Outcome>();
        var shortIdleClient = factory(Duration.ofSeconds(5), Duration.ofMillis(80),
                m -> fastCommitOutcomes.add(m.outcome()))
            .builder("idle-not-finalize", ChatClient.builder(simpleModel("ok")))
            .answerHistory(new AgentAnswerHistory() {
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
                            try {
                                Thread.sleep(160);
                            }
                            catch (InterruptedException ignored) {
                                Thread.currentThread().interrupt();
                            }
                        }
                    };
                }
            })
            .build();
        var complete = shortIdleClient.answerStream(AgentRequest.of("q")).blockLast(Duration.ofSeconds(5));
        assertThat(complete).isInstanceOf(AgentStreamEvent.Complete.class);
        assertThat(fastCommitOutcomes).containsExactly(AgentExecutionMetrics.Outcome.SUCCEEDED);
    }

    @Test
    void rejectsNonAnswerEntrypointsMemoryAdvisorConflictDuplicateHistoryAndEagerStreamExecutionValidation() {
        var noopHistory = new AgentAnswerHistory() {
            @Override
            public void validate(AgentRequest request) {
                if (request.turnId() == null) {
                    throw new IllegalArgumentException("missing turnId");
                }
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
                    }
                };
            }
        };
        var f = factory(Duration.ofSeconds(5), Duration.ofSeconds(5), AgentExecutionMetrics.NOOP);
        var memory = MessageWindowChatMemory.builder().maxMessages(5).build();
        var memoryAdvisor = MessageChatMemoryAdvisor.builder(memory).build();

        // Duplicate answerHistory on Builder
        assertThatIllegalStateException().isThrownBy(() -> f.builder("dup-h", ChatClient.builder(simpleModel("ok")))
            .answerHistory(noopHistory)
            .answerHistory(noopHistory));

        // Build-time MemoryAdvisor + auto history conflict
        assertThatIllegalArgumentException().isThrownBy(
                () -> f.builder("mem-conflict", ChatClient.builder(simpleModel("ok")).defaultAdvisors(memoryAdvisor))
                    .answerHistory(noopHistory)
                    .build());

        var client = f.builder("hist-only", ChatClient.builder(simpleModel("ok"))).answerHistory(noopHistory).build();

        // Eager validation on streamExecution (before subscribing!)
        assertThatIllegalArgumentException().isThrownBy(() -> client.streamExecution(AgentRequest.of("q")))
            .withMessageContaining("missing turnId");

        // Reject entity / chatResponse / chatResponseStream
        var req = AgentRequest.builder("q").turnId(UUID.randomUUID()).build();
        assertThatIllegalStateException().isThrownBy(() -> client.entity(req, String.class));
        assertThatIllegalStateException().isThrownBy(() -> client.chatResponse(req));
        assertThatIllegalStateException().isThrownBy(() -> client.chatResponseStream(req));

        // Dynamic MemoryAdvisor conflict via AgentConversations.request
        var conversations = new AgentConversations("ns", memory);
        var memReq = conversations.request(new AgentConversations.Key("t", "s", "c"), "q");
        var combined = AgentRequest.builder(memReq.message())
            .metadata(memReq.metadata())
            .memoryConversationId(memReq.memoryConversationId())
            .turnId(UUID.randomUUID())
            .configure(spec -> spec.advisors(memoryAdvisor))
            .build();
        assertThatThrownBy(() -> client.answer(combined)).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseInstanceOf(IllegalArgumentException.class)
            .hasRootCauseMessage("automatic conversation history cannot be combined with MemoryAdvisor");
    }

    @Test
    void strictEvidencePolicyEvaluateOverridePreventsOverrideBypassAndSkipsCommit() {
        var committed = new AtomicInteger();
        var overrideAdvisor = new CallAdvisor() {
            @Override
            public String getName() {
                return "override";
            }

            @Override
            public int getOrder() {
                return 0;
            }

            @Override
            public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
                var ctx = AgentRequestContext.from(request);
                var resp = chain.nextCall(request);
                ctx.setAnswerOverride(new AgentClient.Answer("ungrounded override", AnswerEvidenceStatus.NO_SOURCE, "",
                        List.of(), ctx.executionId()));
                return resp;
            }
        };
        var strictPolicy = new EvidencePolicy() {
            @Override
            public AgentClient.Answer evaluateOverride(AgentClient.Answer override, EvidenceTrace trace,
                    String executionId) {
                throw new IllegalStateException("override rejected by strict policy");
            }
        };
        var client = factory(Duration.ofSeconds(5), Duration.ofSeconds(5), AgentExecutionMetrics.NOOP)
            .builder("override-guard", ChatClient.builder(simpleModel("raw")).defaultAdvisors(overrideAdvisor))
            .evidencePolicy(strictPolicy)
            .answerHistory(new AgentAnswerHistory() {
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
                            committed.incrementAndGet();
                        }
                    };
                }
            })
            .build();

        assertThatThrownBy(() -> client.answer(AgentRequest.of("q"))).isInstanceOf(AgentExecutionException.class)
            .hasRootCauseMessage("override rejected by strict policy");
        assertThat(committed).hasValue(0);
    }

}
