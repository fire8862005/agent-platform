package com.example.agentplatform.demo;

import com.example.agentplatform.core.ToolEvidence;
import com.example.agentplatform.springai.*;
import com.example.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AgentBindingTest {

    @Test
    void definitionBuilderKeepsToolsAndPolicyWhenSharedByFactoryAndRuntime() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class)))
            .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("未经查询的回答")))));
        when(model.stream(any(Prompt.class)))
            .thenReturn(Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("未经查询的回答"))))));
        var settings = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(request -> List.of(tool("unbound.query")), new ObjectMapper(), settings,
                ObservationRegistry.NOOP);
        var factory = new AgentChatServiceFactory(executor, settings);
        var builder = AgentDefinition.builder("customer", ChatClient.builder(model).build())
            .tools(ToolCallbackProvider.from(tool("customer.query")))
            .evidencePolicy(new StrictEvidencePolicy());
        var definition = builder.build();
        var registry = new InMemoryAgentRegistry();
        registry.register(definition);
        var runtime = new AgentRuntime(registry, factory);

        assertThat(factory.create(definition).answer(AgentRequest.builder("查询").build()).evidenceStatus())
            .isEqualTo(AnswerEvidenceStatus.BLOCKED);
        var events = runtime.answerStream(AgentRequest.builder("查询").agentId("customer").build())
            .collectList()
            .block(Duration.ofSeconds(5));
        assertThat(events).noneMatch(AgentStreamEvent.Delta.class::isInstance);
        assertThat(events.getLast()).isInstanceOfSatisfying(AgentStreamEvent.Complete.class,
                complete -> assertThat(complete.result().evidenceStatus()).isEqualTo(AnswerEvidenceStatus.BLOCKED));

        var plain = builder.tools().evidencePolicy(new EvidencePolicy()).build();
        assertThat(factory.create(plain).answer(AgentRequest.builder("你好").build()).evidenceStatus())
            .isEqualTo(AnswerEvidenceStatus.NO_SOURCE);
        assertThat(runtime.answer(AgentRequest.builder("查询").agentId("customer").build()).evidenceStatus())
            .isEqualTo(AnswerEvidenceStatus.BLOCKED);
        var prompts = org.mockito.ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(3)).call(prompts.capture());
        assertThat(prompts.getAllValues()).satisfiesExactly(
                prompt -> assertThat(((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks())
                    .extracting(callback -> callback.getToolDefinition().name())
                    .containsExactly("customer.query"),
                prompt -> assertThat(((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks()).isEmpty(),
                prompt -> assertThat(((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks())
                    .extracting(callback -> callback.getToolDefinition().name())
                    .containsExactly("customer.query"));
    }

    @Test
    void definitionBuilderDefaultsToNoToolsAndSupportsRequestBasedSelection() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class)))
            .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("回答")))));
        var settings = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(request -> List.of(tool("unbound.query")), new ObjectMapper(), settings,
                ObservationRegistry.NOOP);
        var factory = new AgentChatServiceFactory(executor, settings);
        var client = ChatClient.builder(model).build();
        var plain = AgentDefinition.builder("plain", client).build();
        var dynamic = AgentDefinition.builder("dynamic", client)
            .toolResolver(request -> Boolean.TRUE.equals(request.context().get("query"))
                    ? List.of(tool("selected.query")) : List.of())
            .build();
        factory.create(plain).answer(AgentRequest.builder("你好").build());
        factory.create(dynamic).answer(AgentRequest.builder("查询").toolContext(Map.of("query", true)).build());
        factory.create(dynamic).answer(AgentRequest.builder("你好").build());
        var prompts = org.mockito.ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(3)).call(prompts.capture());
        assertThat(prompts.getAllValues()).satisfiesExactly(
                prompt -> assertThat(((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks()).isEmpty(),
                prompt -> assertThat(((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks())
                    .extracting(callback -> callback.getToolDefinition().name())
                    .containsExactly("selected.query"),
                prompt -> assertThat(((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks()).isEmpty());
    }

    @Test
    void independentlyBoundAgentsKeepClientToolsContextPolicyAndEvidenceIsolated() {
        var model = mock(ChatModel.class);
        var prompts = new CopyOnWriteArrayList<Prompt>();
        java.util.function.Function<Prompt, ChatResponse> respond = prompt -> {
            prompts.add(prompt);
            var options = (ToolCallingChatOptions) prompt.getOptions();
            options.getToolCallbacks().forEach(tool -> tool.call("{}", new ToolContext(options.getToolContext())));
            return new ChatResponse(List.of(new Generation(new AssistantMessage("response"))));
        };
        when(model.call(any(Prompt.class))).thenAnswer(call -> respond.apply(call.getArgument(0)));
        when(model.stream(any(Prompt.class)))
            .thenAnswer(call -> Flux.defer(() -> Flux.just(respond.apply(call.getArgument(0)))));
        var settings = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(request -> List.of(tool("default.query")), new ObjectMapper(), settings,
                ObservationRegistry.NOOP);
        var factory = new AgentChatServiceFactory(executor, settings);
        var firstClient = ChatClient.builder(model)
            .defaultSystem("first")
            .defaultOptions(ChatOptions.builder().temperature(0.1).build())
            .build();
        var secondClient = ChatClient.builder(model)
            .defaultSystem("second")
            .defaultOptions(ChatOptions.builder().temperature(0.8).build())
            .build();
        var first = factory.create(AgentDefinition.builder("test", firstClient)
            .tools(ToolCallbackProvider.from(tool("first.query")))
            .build());
        var second = factory.create(AgentDefinition.builder("test", secondClient)
            .tools(ToolCallbackProvider.from(tool("second.query")))
            .build());
        var plain = factory.create(AgentDefinition.builder("test", secondClient).build());
        var strict = factory.create(AgentDefinition.builder("test", secondClient)
            .toolResolver(request -> List.of())
            .evidencePolicy(new StrictEvidencePolicy())
            .build());

        var a = first.answer(AgentRequest.builder("question").toolContext(Map.of("tenant", "a")).build());
        var b = second.answerStream(AgentRequest.builder("question").toolContext(Map.of("tenant", "b")).build())
            .ofType(AgentStreamEvent.Complete.class)
            .blockLast(Duration.ofSeconds(5))
            .result();
        assertThat(a.evidence()).singleElement()
            .isInstanceOfSatisfying(ToolEvidence.class, item -> assertThat(item.tool()).isEqualTo("first.query"));
        assertThat(b.evidence()).singleElement()
            .isInstanceOfSatisfying(ToolEvidence.class, item -> assertThat(item.tool()).isEqualTo("second.query"));
        assertThat(a.executionId()).isNotEqualTo(b.executionId());
        assertThat(prompts.get(0).getSystemMessage().getText()).isEqualTo("first");
        assertThat(prompts.get(1).getSystemMessage().getText()).isEqualTo("second");
        assertThat(prompts.get(0).getOptions().getTemperature()).isEqualTo(0.1);
        assertThat(prompts.get(1).getOptions().getTemperature()).isEqualTo(0.8);
        assertThat(((ToolCallingChatOptions) prompts.get(0).getOptions()).getToolContext()).containsEntry("tenant",
                "a");
        assertThat(((ToolCallingChatOptions) prompts.get(1).getOptions()).getToolContext()).containsEntry("tenant",
                "b");
        assertThat(plain.answer(AgentRequest.builder("question").build()).evidence()).isEmpty();
        assertThat(strict.answer(AgentRequest.builder("question").build()).evidenceStatus())
            .isEqualTo(AnswerEvidenceStatus.BLOCKED);
        assertThat(plain.answer(AgentRequest.builder("question").build()).evidenceStatus())
            .isEqualTo(AnswerEvidenceStatus.NO_SOURCE);
    }

    @Test
    void sharedExecutorKeepsAgentResolversInLifecycleHooksAcrossConcurrentSubscriptions() {
        var model = mock(ChatModel.class);
        java.util.function.Function<Prompt, ChatResponse> respond = prompt -> {
            var options = (ToolCallingChatOptions) prompt.getOptions();
            options.getToolCallbacks().forEach(tool -> tool.call("{}", new ToolContext(options.getToolContext())));
            return new ChatResponse(List.of(new Generation(new AssistantMessage("response"))));
        };
        when(model.call(any(Prompt.class))).thenAnswer(call -> respond.apply(call.getArgument(0)));
        when(model.stream(any(Prompt.class))).thenAnswer(call -> {
            Prompt prompt = call.getArgument(0);
            return Flux.defer(() -> Flux.just(respond.apply(prompt))).delaySubscription(Duration.ofMillis(10));
        });
        var settings = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(request -> List.of(tool("default.query")), new ObjectMapper(), settings,
                ObservationRegistry.NOOP);
        var factory = new AgentChatServiceFactory(executor, settings);
        var client = ChatClient.builder(model).build();
        var agents = List.of(factory.create(
                AgentDefinition.builder("test", client).tools(ToolCallbackProvider.from(tool("first.query"))).build()),
                factory.create(AgentDefinition.builder("test", client)
                    .tools(ToolCallbackProvider.from(tool("second.query")))
                    .build()),
                factory.create(AgentDefinition.builder("test", client).build()));
        var expectedTools = List.of(List.of("first.query"), List.of("second.query"), List.<String>of());
        var executionIds = new CopyOnWriteArrayList<String>();
        var streams = new java.util.ArrayList<Flux<AgentStreamEvent>>();
        for (int i = 0; i < agents.size(); i++) {
            var agent = agents.get(i);
            var names = expectedTools.get(i);
            java.util.function.Supplier<AgentExecutionLifecycle<AgentChatService.Answer>> lifecycle = () -> new AgentExecutionLifecycle<>() {
                @Override
                public void onStart(AgentRequestContext context) {
                    executionIds.add(context.executionId());
                    assertThat(context.selectTools(new AgentToolRequest("question", Map.of())))
                        .extracting(callback -> callback.getToolDefinition().name())
                        .containsExactlyElementsOf(names);
                }

                @Override
                public void onResult(AgentChatService.Answer answer) {
                    assertThat(answer.evidence()).extracting(item -> ((ToolEvidence) item).tool())
                        .containsExactlyElementsOf(names);
                }
            };
            agent.answer(AgentRequest.builder("question").build(), lifecycle);
            streams.add(agent.answerStream(AgentRequest.builder("question").build(), lifecycle).repeat(1));
        }
        var completed = Flux.merge(streams)
            .ofType(AgentStreamEvent.Complete.class)
            .collectList()
            .block(Duration.ofSeconds(5));
        assertThat(completed).hasSize(6);
        assertThat(executionIds).hasSize(9).doesNotHaveDuplicates();
        var defaultTools = executor.call(context -> context.selectTools(new AgentToolRequest("question", Map.of())));
        assertThat(defaultTools).extracting(callback -> callback.getToolDefinition().name())
            .containsExactly("default.query");
    }

    private ToolCallback tool(String name) {
        return new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name(name).description(name).inputSchema("{}").build();
            }

            public String call(String input) {
                return "{}";
            }
        };
    }

}
