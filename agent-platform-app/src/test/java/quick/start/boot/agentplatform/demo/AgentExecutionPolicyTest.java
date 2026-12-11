package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.core.*;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AgentExecutionPolicyTest {

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void requestAndDefinitionTimeoutsOnlyTightenGlobalPolicy(boolean stream) {
        var model = TestChatModels.create();
        when(model.call(any(Prompt.class))).thenAnswer(call -> {
            Thread.sleep(600);
            return response("late");
        });
        when(model.stream(any(Prompt.class)))
            .thenReturn(Flux.just(response("late")).delaySubscription(Duration.ofMillis(600)));
        var factory = factory();
        var slow = factory.builder("slow", ChatClient.builder(model))
            .executionPolicy(AgentExecutionPolicy.builder().executionTimeout(Duration.ofMillis(120)).build())
            .build();
        var runtime = runtime(slow);
        var relaxed = AgentRequest.builder("question")
            .agentId("slow")
            .executionPolicy(AgentExecutionPolicy.builder().executionTimeout(Duration.ofSeconds(4)).build())
            .toolContextFactory(() -> java.util.Map.of("value", new Object()))
            .build();
        assertThatThrownBy(() -> {
            if (stream)
                runtime.chatResponseStream(relaxed).blockLast(Duration.ofSeconds(2));
            else
                runtime.chatResponse(relaxed);
        }).hasStackTraceContaining("TimeoutException");
        var fast = factory.builder("fast", ChatClient.builder(model)).build();
        var restricted = AgentRequest.builder("question")
            .agentId("fast")
            .executionPolicy(AgentExecutionPolicy.builder().executionTimeout(Duration.ofMillis(120)).build())
            .build();
        assertThatThrownBy(() -> runtime(fast).chatResponse(restricted)).hasStackTraceContaining("TimeoutException");
    }

    @Test
    void requestIdleTimeoutCancelsAnOtherwiseActiveStream() {
        var model = TestChatModels.create();
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response("first"))
            .concatWith(Flux.just(response("late")).delaySubscription(Duration.ofMillis(600))));
        var client = factory().builder("stream", ChatClient.builder(model)).build();
        var received = new AtomicInteger();
        assertThatThrownBy(
                () -> runtime(client)
                    .chatResponseStream(AgentRequest.builder("question")
                        .agentId("stream")
                        .executionPolicy(
                                AgentExecutionPolicy.builder().streamIdleTimeout(Duration.ofMillis(100)).build())
                        .build())
                    .doOnNext(value -> received.incrementAndGet())
                    .blockLast(Duration.ofSeconds(2)))
            .hasStackTraceContaining("TimeoutException");
        assertThat(received).hasValue(1);
    }

    @Test
    void tighterToolBudgetsAreRequestLocalAndDoNotLeakToTheNextExecution() {
        var calls = new AtomicInteger();
        var model = TestChatModels.create();
        when(model.call(any(Prompt.class))).thenAnswer(call -> {
            invoke(call.getArgument(0), 0);
            invoke(call.getArgument(0), 0);
            return response("ok");
        });
        var client = factory().builder("tools", ChatClient.builder(model))
            .toolResolver(input -> List.of(tool("lookup", calls::incrementAndGet)))
            .build();
        var runtime = runtime(client);
        var restricted = AgentRequest.builder("question")
            .agentId("tools")
            .executionPolicy(AgentExecutionPolicy.builder().limits(new AgentExecutionLimits(1, 0, 0)).build())
            .build();
        assertThatThrownBy(() -> runtime.chatResponse(restricted)).hasStackTraceContaining("tool budget exhausted");
        assertThat(calls).hasValue(1);
        assertThat(runtime.chatResponse(AgentRequest.builder("question").agentId("tools").build())
            .chatResponse()
            .getResult()
            .getOutput()
            .getText()).isEqualTo("ok");
        assertThat(calls).hasValue(3);
    }

    @ParameterizedTest
    @CsvSource({ "2,100", "100,1" })
    void childCannotIncreaseParentBudgetAndOwnSubtreeBudgetAlsoApplies(int rootTools, int childTools) {
        var rootModel = TestChatModels.create();
        var childModel = TestChatModels.create();
        var calls = new AtomicInteger();
        var factory = factory();
        var child = factory.builder("child", ChatClient.builder(childModel))
            .executionPolicy(AgentExecutionPolicy.builder().limits(new AgentExecutionLimits(childTools, 0, 0)).build())
            .toolResolver(input -> List.of(tool("lookup", calls::incrementAndGet)))
            .build();
        var childRequest = AgentRequest.builder("child question")
            .agentId("child")
            .executionPolicy(AgentExecutionPolicy.builder().limits(new AgentExecutionLimits(100, 100, 100)).build())
            .build();
        AgentDelegationTool delegation = new AgentDelegationTool() {
            public String targetAgentId() {
                return "child";
            }

            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("delegate").description("delegate").inputSchema("{}").build();
            }

            public String call(String input) {
                throw new AssertionError("context required");
            }

            public String call(String input, ToolContext context) {
                return AgentRequestContext.fromContext(context.getContext())
                    .callAgent(childRequest)
                    .chatResponse()
                    .getResult()
                    .getOutput()
                    .getText();
            }
        };
        var root = factory.builder("root", ChatClient.builder(rootModel))
            .executionPolicy(AgentExecutionPolicy.builder().limits(new AgentExecutionLimits(rootTools, 1, 1)).build())
            .toolResolver(input -> List.of(delegation))
            .build();
        when(rootModel.call(any(Prompt.class))).thenAnswer(call -> response(invoke(call.getArgument(0), 0)));
        when(childModel.call(any(Prompt.class))).thenAnswer(call -> {
            invoke(call.getArgument(0), 0);
            invoke(call.getArgument(0), 0);
            return response("ok");
        });
        assertThatThrownBy(
                () -> runtime(root, child).chatResponse(AgentRequest.builder("question").agentId("root").build()))
            .hasStackTraceContaining("tool budget exhausted");
        assertThat(calls).hasValue(1);
    }

    @ParameterizedTest
    @CsvSource({ "false,answer", "true,answer", "false,answerStream", "true,answerStream", "false,chatResponse",
            "true,chatResponse", "false,chatResponseStream", "true,chatResponseStream", "false,entity", "true,entity" })
    void everyManagedEntryAppliesRequestDeadline(boolean routed, String entry) {
        var model = TestChatModels.create();
        when(model.call(any(Prompt.class))).thenAnswer(call -> {
            Thread.sleep(600);
            return response("{}");
        });
        when(model.stream(any(Prompt.class)))
            .thenReturn(Flux.just(response("{}")).delaySubscription(Duration.ofMillis(600)));
        var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var factory = new AgentClientFactory(
                new AgentRequestExecutor(input -> List.of(), new ObjectMapper(), properties, ObservationRegistry.NOOP),
                properties);
        var client = factory.builder("test", ChatClient.builder(model)).build();
        var runtime = runtime(client);
        var request = AgentRequest.builder("question")
            .agentId("test")
            .executionPolicy(AgentExecutionPolicy.builder().executionTimeout(Duration.ofMillis(120)).build())
            .build();
        assertThatThrownBy(() -> {
            switch (entry) {
                case "answer" -> {
                    if (routed)
                        runtime.answer(request);
                    else
                        client.answer(request);
                }
                case "answerStream" -> {
                    if (routed)
                        runtime.answerStream(request).blockLast();
                    else
                        client.answerStream(request).blockLast();
                }
                case "chatResponse" -> {
                    if (routed)
                        runtime.chatResponse(request);
                    else
                        client.chatResponse(request);
                }
                case "chatResponseStream" -> {
                    if (routed)
                        runtime.chatResponseStream(request).blockLast();
                    else
                        client.chatResponseStream(request).blockLast();
                }
                case "entity" -> {
                    if (routed)
                        runtime.entity(request, Object.class);
                    else
                        client.entity(request, Object.class);
                }
                default -> throw new AssertionError(entry);
            }
        }).hasStackTraceContaining("TimeoutException");
    }

    @Test
    void policyRejectsInvalidDurationsAndRetainsTheTightestValues() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> AgentExecutionPolicy.builder().executionTimeout(Duration.ZERO).build());
        assertThatIllegalArgumentException()
            .isThrownBy(() -> AgentExecutionPolicy.builder().streamIdleTimeout(Duration.ofSeconds(-1)).build());
        var base = new AgentExecutionPolicy(Duration.ofSeconds(3), Duration.ofSeconds(2),
                new AgentExecutionLimits(5, 3, 2));
        var effective = base.restrict(new AgentExecutionPolicy(Duration.ofSeconds(4), Duration.ofSeconds(1),
                new AgentExecutionLimits(2, 4, 1)));
        assertThat(effective).isEqualTo(new AgentExecutionPolicy(Duration.ofSeconds(3), Duration.ofSeconds(1),
                new AgentExecutionLimits(2, 3, 1)));
        assertThat(effective.restrict(AgentExecutionPolicy.INHERIT)).isEqualTo(effective);
    }

    @Test
    void nestedDelegationUsesRelativeDepthAndTheChildsShorterDeadline() {
        var rootModel = TestChatModels.create();
        var childModel = TestChatModels.create();
        var leafModel = TestChatModels.create();
        var childRequest = AgentRequest.builder("child task")
            .agentId("child")
            .executionPolicy(AgentExecutionPolicy.builder().executionTimeout(Duration.ofMillis(500)).build())
            .prepare((input, context) -> {
                assertThat(context.remaining()).isPositive().isLessThanOrEqualTo(Duration.ofMillis(500));
                return AgentPreparationResult.empty();
            })
            .build();
        var factory = factory();
        var root = factory.builder("root", ChatClient.builder(rootModel))
            .executionPolicy(AgentExecutionPolicy.builder().limits(new AgentExecutionLimits(2, 2, 2)).build())
            .toolResolver(input -> List.of(delegation(childRequest)))
            .build();
        var child = factory.builder("child", ChatClient.builder(childModel))
            .executionPolicy(AgentExecutionPolicy.builder().limits(new AgentExecutionLimits(1, 1, 1)).build())
            .toolResolver(input -> List.of(delegation(AgentRequest.builder("leaf task").agentId("leaf").build())))
            .build();
        var leaf = factory.builder("leaf", ChatClient.builder(leafModel)).build();
        when(rootModel.call(any(Prompt.class))).thenAnswer(call -> response(invoke(call.getArgument(0), 0)));
        when(childModel.call(any(Prompt.class))).thenAnswer(call -> response(invoke(call.getArgument(0), 0)));
        when(leafModel.call(any(Prompt.class))).thenReturn(response("{\"title\":\"nested\"}"));
        var result = runtime(root, child, leaf).entity(AgentRequest.builder("question").agentId("root").build(),
                new org.springframework.core.ParameterizedTypeReference<java.util.Map<String, String>>() {
                });
        assertThat(result).containsEntry("title", "nested");
        verify(leafModel).call(any(Prompt.class));
    }

    private AgentDelegationTool delegation(AgentRequest request) {
        return new AgentDelegationTool() {
            public String targetAgentId() {
                return request.metadata().agentId();
            }

            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("delegate").description("delegate").inputSchema("{}").build();
            }

            public String call(String input) {
                throw new AssertionError("context required");
            }

            public String call(String input, ToolContext context) {
                return AgentRequestContext.fromContext(context.getContext())
                    .callAgent(request)
                    .chatResponse()
                    .getResult()
                    .getOutput()
                    .getText();
            }
        };
    }

    private AgentClientFactory factory() {
        var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(input -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, properties);
    }

    private AgentRuntime runtime(AgentClient... clients) {
        var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var registry = new InMemoryAgentRegistry();
        for (var client : clients)
            registry.register(client);
        return new AgentRuntime(registry, properties);
    }

    private String invoke(Prompt prompt, int index) {
        var options = (ToolCallingChatOptions) prompt.getOptions();
        return options.getToolCallbacks().get(index).call("{}", new ToolContext(options.getToolContext()));
    }

    private ToolCallback tool(String name, java.util.function.IntSupplier operation) {
        return new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name(name).description(name).inputSchema("{}").build();
            }

            public String call(String input) {
                return String.valueOf(operation.getAsInt());
            }
        };
    }

    private ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

}
