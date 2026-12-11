package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.core.*;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

class ManagedAgentRuntimeTest {

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({ "false,false", "true,false", "false,true", "true,true" })
    void textEntrypointsUseManagedDelegationWithoutInheritingParentMemory(boolean streaming, boolean ownMemory) {
        var root = TestChatModels.create();
        var child = TestChatModels.create();
        var childMemory = new AtomicReference<Object>();
        var childBuilder = ChatClient.builder(child)
            .defaultAdvisors(new org.springframework.ai.chat.client.advisor.api.BaseAdvisor() {
                public org.springframework.ai.chat.client.ChatClientRequest before(
                        org.springframework.ai.chat.client.ChatClientRequest request,
                        org.springframework.ai.chat.client.advisor.api.AdvisorChain chain) {
                    childMemory
                        .set(request.context().get(org.springframework.ai.chat.memory.ChatMemory.CONVERSATION_ID));
                    return request;
                }

                public org.springframework.ai.chat.client.ChatClientResponse after(
                        org.springframework.ai.chat.client.ChatClientResponse response,
                        org.springframework.ai.chat.client.advisor.api.AdvisorChain chain) {
                    return response;
                }

                public int getOrder() {
                    return 0;
                }

                public String getName() {
                    return "child-memory-observer";
                }
            });
        define("worker", factory -> factory.builder("worker", childBuilder).build());
        when(child.call(any(Prompt.class))).thenReturn(response("worker-answer"));
        var contexts = new CopyOnWriteArrayList<quick.start.boot.agentplatform.core.ExecutionMetadata>();
        var childRequest = AgentRequest.builder("subtask").agentId("worker");
        if (ownMemory)
            childRequest.memoryConversationId("worker-memory");
        define("root", factory -> factory.builder("root", ChatClient.builder(root))
            .toolResolver(ignored -> List
                .of(delegation(parent -> parent.callAgent(childRequest.build(), () -> new AgentExecutionLifecycle<>() {
                    public void onStart(AgentRequestContext context) {
                        contexts.add(context.executionContext().metadata());
                    }
                }).chatResponse().getResult().getOutput().getText())))
            .build());
        when(root.call(any(Prompt.class))).thenAnswer(call -> response(invoke(call.getArgument(0), 0)));
        when(root.stream(any(Prompt.class))).thenAnswer(call -> Flux.just(response(invoke(call.getArgument(0), 0))));
        var runtime = runtime(AgentExecutionLimits.DEFAULT, Duration.ofSeconds(10));
        var request = AgentRequest.builder("question")
            .agentId("root")
            .conversationId("parent-correlation")
            .memoryConversationId("parent-memory")
            .build();
        var answer = streaming ? runtime.answerStream(request)
            .ofType(AgentStreamEvent.Complete.class)
            .blockLast(Duration.ofSeconds(5))
            .result() : runtime.answer(request);
        assertThat(answer.answer()).isEqualTo("worker-answer");
        assertThat(childMemory).hasValue(ownMemory ? "worker-memory" : null);
        assertThat(contexts.getFirst().conversationId()).isEqualTo("parent-correlation");
        assertThat(contexts.getFirst().agentId()).isEqualTo("worker");
        assertThat(events.stream().filter(event -> event instanceof AgentExecutionEvent.Completed)).hasSize(2);
    }

    @Test
    void childPreparationUsesTheParentsRemainingDeadlineAndCancelsItsOwnedResource() throws Exception {
        var root = TestChatModels.create();
        var child = TestChatModels.create();
        worker(child, List.of());
        var parentEntered = new CountDownLatch(1);
        var releaseParent = new CountDownLatch(1);
        var childEntered = new CountDownLatch(1);
        var releaseChild = new CountDownLatch(1);
        var childClosed = new CountDownLatch(1);
        var remaining = new AtomicReference<Duration>();
        var childRequest = AgentRequest.builder("task").agentId("worker").prepare((input, context) -> {
            remaining.set(context.remaining());
            context.register(() -> {
                childClosed.countDown();
                releaseChild.countDown();
            });
            childEntered.countDown();
            try {
                releaseChild.await(5, TimeUnit.SECONDS);
            }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            context.ensureActive();
            return AgentPreparationResult.empty();
        }).build();
        define("root",
                factory -> factory.builder("root", ChatClient.builder(root))
                    .toolResolver(ignored -> List.of(delegation(parent -> parent.callAgent(childRequest).toString())))
                    .build());
        when(root.stream(any(Prompt.class))).thenAnswer(call -> Flux.just(response(invoke(call.getArgument(0), 0))));
        var request = AgentRequest.builder("question").metadata(metadata).prepare((input, context) -> {
            parentEntered.countDown();
            try {
                if (!releaseParent.await(5, TimeUnit.SECONDS))
                    throw new AssertionError("release parent");
            }
            catch (InterruptedException error) {
                throw new AssertionError(error);
            }
            return AgentPreparationResult.empty();
        }).build();
        try (var worker = Executors.newSingleThreadExecutor()) {
            var running = worker
                .submit(() -> runtime(AgentExecutionLimits.DEFAULT, Duration.ofSeconds(2)).chatResponseStream(request)
                    .blockLast(Duration.ofSeconds(4)));
            try {
                assertThat(parentEntered.await(3, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> running.get(1100, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                releaseParent.countDown();
                assertThat(childEntered.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(remaining.get()).isLessThan(Duration.ofMillis(1200));
                assertThatThrownBy(() -> running.get(3, TimeUnit.SECONDS)).hasStackTraceContaining("TimeoutException");
                assertThat(childClosed.await(2, TimeUnit.SECONDS)).isTrue();
                verify(child, never()).call(any(Prompt.class));
            }
            finally {
                releaseParent.countDown();
                releaseChild.countDown();
            }
        }
    }

    private final List<AgentExecutionEvent> events = new CopyOnWriteArrayList<>();

    private final CountDownLatch cancelledEvents = new CountDownLatch(2);

    private final Map<String, java.util.function.Function<AgentClientFactory, AgentClient>> specs = new LinkedHashMap<>();

    private final ExecutionMetadata metadata = new ExecutionMetadata("root", "conversation", "subject", "tenant");

    private void define(String id, java.util.function.Function<AgentClientFactory, AgentClient> spec) {
        specs.put(id, spec);
    }

    private AgentRuntime runtime(AgentExecutionLimits limits, Duration duration) {
        var properties = new AgentProperties(20000, 32000, "", duration, Duration.ofSeconds(5), Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP, event -> {
                    events.add(event);
                    if (event instanceof AgentExecutionEvent.Cancelled)
                        cancelledEvents.countDown();
                }, limits);
        var factory = new AgentClientFactory(executor, properties);
        var registry = new InMemoryAgentRegistry();
        specs.values().forEach(spec -> registry.register(spec.apply(factory)));
        return new AgentRuntime(registry, properties);
    }

    private ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private ToolCallback tool(String name, java.util.function.Function<ToolContext, String> operation) {
        return new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name(name).description(name).inputSchema("{}").build();
            }

            public String call(String input) {
                throw new AssertionError("context required");
            }

            public String call(String input, ToolContext context) {
                return operation.apply(context);
            }
        };
    }

    private String invoke(Prompt prompt, int index) {
        var options = (ToolCallingChatOptions) prompt.getOptions();
        return options.getToolCallbacks().get(index).call("{}", new ToolContext(options.getToolContext()));
    }

    @Test
    void ownsRequestSelectionAndContextWhilePreservingTheFullResponse() {
        var model = TestChatModels.create();
        var forbidden = tool("stale-default", ignored -> {
            throw new AssertionError("default tool escaped");
        });
        var seen = new AtomicReference<ExecutionContext>();
        var selected = tool("allowed", context -> {
            seen.set(AgentRequestContext.fromContext(context.getContext()).executionContext());
            return "tool-output";
        });
        var configured = new java.util.concurrent.atomic.AtomicBoolean();
        define("root", factory -> factory.builder("root", ChatClient.builder(model).defaultTools(forbidden))
            .toolResolver(request -> {
                assertThat(configured).isTrue();
                assertThat(AgentRequestContext.fromContext(request.context()).executionContext().metadata())
                    .isEqualTo(metadata);
                return List.of(selected);
            })
            .evidencePolicy(new EvidencePolicy())
            .build());
        var raw = response("<think>reasoning</think>answer");
        when(model.stream(any(Prompt.class))).thenAnswer(call -> {
            Prompt prompt = call.getArgument(0);
            assertThat(((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks())
                .extracting(callback -> callback.getToolDefinition().name())
                .containsExactly("allowed");
            assertThat(prompt.getUserMessage().getText()).isEqualTo("business question");
            assertThat(invoke(prompt, 0)).isEqualTo("tool-output");
            return Flux.just(raw);
        });
        var runtime = runtime(AgentExecutionLimits.DEFAULT, Duration.ofSeconds(10));
        var stream = runtime
            .chatResponseStream(AgentRequest.builder("question").metadata(metadata).configure(request -> {
                configured.set(true);
                request.user("business question");
            }).build());
        assertThat(events).isEmpty();
        assertThat(stream.blockLast().chatResponse()).isSameAs(raw);
        assertThat(seen.get().metadata()).isEqualTo(metadata);
        assertThat(events).extracting(Object::getClass)
            .containsExactly(AgentExecutionEvent.Started.class, AgentExecutionEvent.ToolStarted.class,
                    AgentExecutionEvent.ToolCompleted.class, AgentExecutionEvent.Completed.class);
    }

    private void worker(ChatModel model, List<ToolCallback> tools) {
        define("worker",
                factory -> factory.builder("worker", ChatClient.builder(model))
                    .toolResolver(ignored -> tools)
                    .evidencePolicy(new EvidencePolicy())
                    .build());
    }

    private AgentDelegationTool delegation(java.util.function.Function<AgentRequestContext, String> call) {
        return new AgentDelegationTool() {
            public String targetAgentId() {
                return "worker";
            }

            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("delegate").description("delegate").inputSchema("{}").build();
            }

            public String call(String input) {
                throw new AssertionError("context required");
            }

            public String call(String input, ToolContext context) {
                return call.apply(AgentRequestContext.fromContext(context.getContext()));
            }
        };
    }

    @Test
    void delegatesWithLineageExplicitContextAndIsolatedTools() {
        var root = TestChatModels.create();
        var child = TestChatModels.create();
        var contexts = new CopyOnWriteArrayList<ExecutionContext>();
        worker(child, List.of(tool("child-tool", context -> {
            assertThat(context.getContext()).containsEntry("selected", "context").doesNotContainKey("private-memory");
            contexts.add(AgentRequestContext.fromContext(context.getContext()).executionContext());
            return "child-evidence";
        })));
        when(child.call(any(Prompt.class))).thenAnswer(call -> {
            assertThat(invoke(call.getArgument(0), 0)).isEqualTo("child-evidence");
            return response("child-answer");
        });
        var delegate = delegation(parent -> {
            contexts.add(parent.executionContext());
            var answer = parent.callAgent(AgentRequest.builder("subtask")
                .agentId("worker")
                .toolContext(Map.of("selected", "context"))
                .build());
            assertThat(parent.evidence()).isEmpty();
            return answer.chatResponse().getResult().getOutput().getText();
        });
        define("root",
                factory -> factory.builder("root", ChatClient.builder(root))
                    .toolResolver(ignored -> List.of(delegate))
                    .evidencePolicy(new EvidencePolicy())
                    .build());
        when(root.stream(any(Prompt.class))).thenAnswer(call -> Flux.just(response(invoke(call.getArgument(0), 0))));
        var runtime = runtime(AgentExecutionLimits.DEFAULT, Duration.ofSeconds(10));
        assertThat(runtime
            .chatResponseStream(AgentRequest.builder("question")
                .metadata(metadata)
                .toolContext(Map.of("private-memory", "secret"))
                .build())
            .blockLast()
            .chatResponse()
            .getResult()
            .getOutput()
            .getText()).isEqualTo("child-answer");
        assertThat(contexts).hasSize(2);
        assertThat(contexts.get(1).parentExecutionId()).isEqualTo(contexts.getFirst().executionId());
        assertThat(contexts.get(1).rootExecutionId()).isEqualTo(contexts.getFirst().executionId());
        assertThat(contexts.get(1).depth()).isEqualTo(1);
        assertThat(contexts.get(1).metadata().subjectId()).isEqualTo("subject");
        assertThat(events.stream().filter(event -> event instanceof AgentExecutionEvent.Completed)).hasSize(2);
    }

    @Test
    void sharedBudgetStopsChildToolsBeforeTheirSideEffects() {
        var calls = new AtomicInteger();
        var root = TestChatModels.create();
        var child = TestChatModels.create();
        worker(child, List.of(tool("child-tool", ignored -> {
            calls.incrementAndGet();
            return "result";
        })));
        when(child.call(any(Prompt.class))).thenAnswer(call -> response(invoke(call.getArgument(0), 0)));
        define("root", factory -> factory.builder("root", ChatClient.builder(root))
            .toolResolver(ignored -> List
                .of(delegation(parent -> parent.callAgent(AgentRequest.builder("task").agentId("worker").build())
                    .chatResponse()
                    .getResult()
                    .getOutput()
                    .getText())))
            .evidencePolicy(new EvidencePolicy())
            .build());
        when(root.stream(any(Prompt.class))).thenAnswer(call -> Flux.just(response(invoke(call.getArgument(0), 0))));
        var runtime = runtime(new AgentExecutionLimits(1, 1, 1), Duration.ofSeconds(10));
        assertThatThrownBy(() -> runtime.chatResponseStream(AgentRequest.builder("question").metadata(metadata).build())
            .blockLast()).hasStackTraceContaining("shared tool budget exhausted");
        assertThat(calls).hasValue(0);
    }

    @Test
    void cancellingRootInterruptsActiveChildAndClosesBothExecutions() throws Exception {
        var root = TestChatModels.create();
        var child = TestChatModels.create();
        var entered = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        var childClosed = new CountDownLatch(1);
        var childCancelled = new AtomicInteger();
        worker(child, List.of());
        when(child.call(any(Prompt.class))).thenAnswer(call -> {
            entered.countDown();
            try {
                new CountDownLatch(1).await(10, TimeUnit.SECONDS);
            }
            catch (InterruptedException expected) {
                Thread.currentThread().interrupt();
            }
            finally {
                stopped.countDown();
            }
            return response("late");
        });
        define("root", factory -> factory.builder("root", ChatClient.builder(root))
            .toolResolver(ignored -> List
                .of(delegation(parent -> parent.callAgent(AgentRequest.builder("task").agentId("worker").build(),
                        () -> new AgentExecutionLifecycle<>() {
                            public void onStart(AgentRequestContext context) {
                                assertThat(context.executionContext().depth()).isEqualTo(1);
                            }

                            public void onCancel() {
                                childCancelled.incrementAndGet();
                            }

                            public void close() {
                                childClosed.countDown();
                            }
                        })
                    .chatResponse()
                    .getResult()
                    .getOutput()
                    .getText())))
            .evidencePolicy(new EvidencePolicy())
            .build());
        when(root.stream(any(Prompt.class))).thenAnswer(call -> Flux.just(response(invoke(call.getArgument(0), 0))));
        var subscription = runtime(AgentExecutionLimits.DEFAULT, Duration.ofSeconds(10))
            .chatResponseStream(AgentRequest.builder("question").metadata(metadata).build())
            .subscribe(ignored -> {
            }, ignored -> {
            });
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            subscription.dispose();
            assertThat(stopped.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(cancelledEvents.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(childClosed.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(childCancelled).hasValue(1);
            assertThat(events.stream().filter(event -> event instanceof AgentExecutionEvent.Cancelled)).hasSize(2);
        }
        finally {
            subscription.dispose();
        }
    }

    @Test
    void executesTheRealSpringToolLoopWithManagedCallbacks() {
        var model = TestChatModels.create();
        var effects = new AtomicInteger();
        var selected = tool("lookup", context -> {
            assertThat(AgentRequestContext.fromContext(context.getContext()).executionContext().metadata())
                .isEqualTo(metadata);
            effects.incrementAndGet();
            return "verified-result";
        });
        var toolResponse = new ChatResponse(List.of(new Generation(AssistantMessage.builder()
            .content("")
            .toolCalls(List.of(new AssistantMessage.ToolCall("call-1", "function", "lookup", "{}")))
            .build())));
        when(model.call(any(Prompt.class))).thenReturn(toolResponse, response("final-answer"));
        var clientBuilder = ChatClient.builder(model)
            .defaultAdvisors(org.springframework.ai.chat.client.advisor.ToolCallingAdvisor.builder().build());
        define("root",
                factory -> factory.builder("root", clientBuilder)
                    .toolResolver(ignored -> List.of(selected))
                    .evidencePolicy(new EvidencePolicy())
                    .build());
        var answer = runtime(AgentExecutionLimits.DEFAULT, Duration.ofSeconds(10))
            .chatResponse(AgentRequest.builder("question").metadata(metadata).build());
        assertThat(answer.chatResponse().getResult().getOutput().getText()).isEqualTo("final-answer");
        assertThat(effects).hasValue(1);
        var prompts = org.mockito.ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(2)).call(prompts.capture());
        assertThat(prompts.getAllValues().get(1).getInstructions())
            .anyMatch(message -> message instanceof org.springframework.ai.chat.messages.ToolResponseMessage);
        assertThat(events).extracting(Object::getClass)
            .containsExactly(AgentExecutionEvent.Started.class, AgentExecutionEvent.ToolStarted.class,
                    AgentExecutionEvent.ToolCompleted.class, AgentExecutionEvent.Completed.class);
        assertThat(((AgentExecutionEvent.Started) events.getFirst()).mode()).isEqualTo("sync");
    }

    @Test
    void rejectsUnselectedDelegationBeforeLookingUpOrInvokingChild() {
        var model = TestChatModels.create();
        var child = TestChatModels.create();
        worker(child, List.of());
        define("root",
                factory -> factory.builder("root", ChatClient.builder(model))
                    .toolResolver(ignored -> List.of())
                    .evidencePolicy(new EvidencePolicy())
                    .build());
        when(model.call(any(Prompt.class))).thenAnswer(call -> {
            var options = (ToolCallingChatOptions) ((Prompt) call.getArgument(0)).getOptions();
            var context = AgentRequestContext.fromContext(options.getToolContext());
            context.callAgent(AgentRequest.builder("task").agentId("worker").build());
            return response("unreachable");
        });
        assertThatThrownBy(() -> runtime(AgentExecutionLimits.DEFAULT, Duration.ofSeconds(10))
            .chatResponse(AgentRequest.builder("question").metadata(metadata).build()))
            .hasStackTraceContaining("delegation target not selected");
        verify(child, never()).call(any(Prompt.class));
        verify(child, never()).stream(any(Prompt.class));
    }

    @Test
    void sharedChildBudgetAndDepthLimitStopDelegation() {
        for (var limits : List.of(new AgentExecutionLimits(10, 0, 1), new AgentExecutionLimits(10, 1, 0))) {
            specs.clear();
            var model = TestChatModels.create();
            var child = TestChatModels.create();
            worker(child, List.of());
            define("root", factory -> factory.builder("root", ChatClient.builder(model))
                .toolResolver(ignored -> List
                    .of(delegation(parent -> parent.callAgent(AgentRequest.builder("task").agentId("worker").build())
                        .chatResponse()
                        .getResult()
                        .getOutput()
                        .getText())))
                .evidencePolicy(new EvidencePolicy())
                .build());
            when(model.call(any(Prompt.class))).thenAnswer(call -> response(invoke(call.getArgument(0), 0)));
            assertThatThrownBy(() -> runtime(limits, Duration.ofSeconds(10))
                .chatResponse(AgentRequest.builder("question").metadata(metadata).build())).hasStackTraceContaining(
                        limits.maxDepth() == 0 ? "delegation depth exhausted" : "shared child budget exhausted");
            verify(child, never()).call(any(Prompt.class));
            verify(child, never()).stream(any(Prompt.class));
        }
    }

    @Test
    void rootDeadlineEndsAnActiveChildWithoutASeparateChildTimeBudget() throws Exception {
        var root = TestChatModels.create();
        var child = TestChatModels.create();
        var entered = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        worker(child, List.of());
        when(child.call(any(Prompt.class))).thenAnswer(call -> {
            entered.countDown();
            try {
                new CountDownLatch(1).await(10, TimeUnit.SECONDS);
            }
            finally {
                stopped.countDown();
            }
            return response("late");
        });
        define("root", factory -> factory.builder("root", ChatClient.builder(root))
            .toolResolver(ignored -> List
                .of(delegation(parent -> parent.callAgent(AgentRequest.builder("task").agentId("worker").build())
                    .chatResponse()
                    .getResult()
                    .getOutput()
                    .getText())))
            .evidencePolicy(new EvidencePolicy())
            .build());
        when(root.stream(any(Prompt.class))).thenAnswer(call -> {
            new CountDownLatch(1).await(300, TimeUnit.MILLISECONDS);
            return Flux.just(response(invoke(call.getArgument(0), 0)));
        });
        assertThatThrownBy(() -> runtime(AgentExecutionLimits.DEFAULT, Duration.ofSeconds(2))
            .chatResponseStream(AgentRequest.builder("question").metadata(metadata).build())
            .blockLast(Duration.ofSeconds(4))).hasStackTraceContaining("TimeoutException");
        assertThat(entered.getCount()).isZero();
        assertThat(stopped.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(events).anySatisfy(event -> {
            assertThat(event).isInstanceOf(AgentExecutionEvent.Failed.class);
            assertThat(event.context().depth()).isZero();
            assertThat(((AgentExecutionEvent.Failed) event).timedOut()).isTrue();
        });
    }

}
