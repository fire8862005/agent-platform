package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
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

class AgentRequestIntegrationTest {

    private final AgentProperties settings = new AgentProperties(2000, 32000, "", Duration.ofSeconds(10),
            Duration.ofSeconds(5), Duration.ofSeconds(5));

    private AgentClientFactory factory() {
        return new AgentClientFactory(
                new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), settings, ObservationRegistry.NOOP),
                settings);
    }

    private ChatResponse response() {
        return new ChatResponse(List.of(new Generation(new AssistantMessage("answer"))));
    }

    @Test
    void eachSubscriptionSharesOneFreshContextAcrossRegistryResolverAndTool() {
        var registryScopes = new CopyOnWriteArrayList<Object>();
        var resolverScopes = new CopyOnWriteArrayList<Object>();
        var toolScopes = new CopyOnWriteArrayList<Object>();
        var allocations = new AtomicInteger();
        var model = mock(ChatModel.class);
        ToolCallback callback = new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("query").description("query").inputSchema("{}").build();
            }

            public String call(String input) {
                throw new AssertionError("context required");
            }

            public String call(String input, ToolContext context) {
                toolScopes.add(context.getContext().get("scope"));
                return "{}";
            }
        };
        var definition = AgentDefinition.builder("agent", ChatClient.builder(model).build()).toolResolver(request -> {
            resolverScopes.add(request.context().get("scope"));
            return List.of(callback);
        }).build();
        AgentRegistry registry = new AgentRegistry() {
            public Optional<AgentDefinition> find(String id) {
                return Optional.of(definition);
            }

            public Optional<AgentDefinition> find(String id, AgentToolRequest request) {
                registryScopes.add(request.context().get("scope"));
                return find(id);
            }
        };
        when(model.stream(any(Prompt.class))).thenAnswer(invocation -> {
            var options = (ToolCallingChatOptions) ((Prompt) invocation.getArgument(0)).getOptions();
            options.getToolCallbacks().getFirst().call("{}", new ToolContext(options.getToolContext()));
            return Flux.just(response());
        });
        var runtime = new AgentRuntime(registry, factory());
        var request = AgentRequest.builder("question").agentId("agent").toolContextFactory(() -> {
            allocations.incrementAndGet();
            return Map.of("scope", new Object());
        }).build();
        var stream = runtime.answerStream(request).ofType(AgentStreamEvent.Complete.class);
        assertThat(allocations).hasValue(0);
        var first = stream.blockLast(Duration.ofSeconds(5)).result();
        var second = stream.blockLast(Duration.ofSeconds(5)).result();
        assertThat(allocations).hasValue(2);
        assertThat(first.executionId()).isNotEqualTo(second.executionId());
        assertThat(registryScopes).hasSize(2);
        assertThat(registryScopes.getFirst()).isNotSameAs(registryScopes.getLast());
        for (int i = 0; i < 2; i++) {
            assertThat(resolverScopes.get(i)).isSameAs(registryScopes.get(i));
            assertThat(toolScopes.get(i)).isSameAs(registryScopes.get(i));
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = { false, true })
    void explicitMemoryConversationIsIndependentFromExecutionCorrelation(boolean metadataLast) {
        var model = mock(ChatModel.class);
        var prompts = new CopyOnWriteArrayList<Prompt>();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            prompts.add(invocation.getArgument(0));
            return response();
        });
        var memory = MessageWindowChatMemory.builder().build();
        var client = ChatClient.builder(model)
            .defaultAdvisors(MessageChatMemoryAdvisor.builder(memory).build())
            .build();
        var service = factory().create(AgentDefinition.builder("memory", client).build());
        var metadata = new CopyOnWriteArrayList<quick.start.boot.agentplatform.core.ExecutionMetadata>();
        service.answer(memoryRequest("first-question", "a", metadataLast), () -> new AgentExecutionLifecycle<>() {
            public void onStart(AgentRequestContext context) {
                metadata.add(context.executionContext().metadata());
            }
        });
        service.answer(memoryRequest("second-question", "a", metadataLast));
        service.answer(memoryRequest("another-conversation", "b", metadataLast));
        assertThatThrownBy(() -> service.answer(AgentRequest.builder("correlation-only").conversationId("a").build()))
            .hasRootCauseMessage("conversationId cannot be null");
        verify(model, times(3)).call(any(Prompt.class));
        assertThat(metadata.getFirst().agentId()).isEqualTo("memory");
        assertThat(metadata.getFirst().conversationId()).isEqualTo("execution-a");
        assertThat(prompts.get(1).getInstructions()).extracting(message -> message.getText())
            .contains("first-question");
        assertThat(prompts.get(2).getInstructions()).extracting(message -> message.getText())
            .doesNotContain("first-question", "second-question");
    }

    private AgentRequest memoryRequest(String message, String memoryId, boolean metadataLast) {
        var correlation = new quick.start.boot.agentplatform.core.ExecutionMetadata("memory", "execution-" + memoryId,
                null, null, null);
        var request = AgentRequest.builder(message);
        if (metadataLast) {
            request.memoryConversationId(memoryId).metadata(correlation).conversationId(correlation.conversationId());
        }
        else {
            request.metadata(correlation).conversationId(correlation.conversationId()).memoryConversationId(memoryId);
        }
        return request.build();
    }

    @Test
    void boundServiceRejectsAnotherAgentIdBeforeAllocatingContextOrStartingResources() {
        var model = mock(ChatModel.class);
        var allocations = new AtomicInteger();
        var service = factory().create(AgentDefinition.builder("bound", ChatClient.builder(model).build()).build());
        var request = AgentRequest.builder("question").agentId("other").toolContextFactory(() -> {
            allocations.incrementAndGet();
            return Map.of();
        }).build();
        assertThatThrownBy(() -> service.answer(request)).isInstanceOf(AgentRequestValidationException.class);
        assertThatThrownBy(() -> service.answerStream(request)).isInstanceOf(AgentRequestValidationException.class);
        assertThat(allocations).hasValue(0);
        verify(model, never()).call(any(Prompt.class));
        verify(model, never()).stream(any(Prompt.class));
    }

}
