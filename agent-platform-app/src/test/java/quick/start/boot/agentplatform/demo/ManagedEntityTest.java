package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.core.ParameterizedTypeReference;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ManagedEntityTest {

    @Test
    void entityUsesPreparationRoutingToolsAndTypedLifecycle() {
        var model = TestChatModels.create();
        var prepared = new AtomicInteger();
        var toolCalls = new AtomicInteger();
        var values = new CopyOnWriteArrayList<Summary>();
        var stages = new CopyOnWriteArrayList<String>();
        var ids = new CopyOnWriteArrayList<String>();
        ToolCallback tool = new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("lookup").description("lookup").inputSchema("{}").build();
            }

            public String call(String input) {
                toolCalls.incrementAndGet();
                return "found";
            }
        };
        when(model.call(any(Prompt.class))).thenAnswer(call -> {
            Prompt prompt = call.getArgument(0);
            assertThat(prompt.getSystemMessage().getText()).isEqualTo("prepared system");
            var options = (ToolCallingChatOptions) prompt.getOptions();
            assertThat(options.getToolCallbacks()).hasSize(1);
            options.getToolCallbacks().getFirst().call("{}", new ToolContext(options.getToolContext()));
            return response("{\"title\":\"found\"}");
        });
        var properties = properties();
        var factory = factory(properties);
        var client = factory.builder("report", ChatClient.builder(model)).toolResolver(input -> {
            assertThat(input.context()).containsEntry("lookup", true);
            return List.of(tool);
        }).build();
        var registry = new InMemoryAgentRegistry();
        registry.register(client);
        var runtime = new AgentRuntime(registry, properties);
        var request = AgentRequest.builder("summarize")
            .agentId("report")
            .toolContextFactory(() -> Map.of("request", new Object()))
            .prepare((input, context) -> {
                prepared.incrementAndGet();
                return AgentPreparationResult.builder()
                    .system(new org.springframework.ai.chat.messages.SystemMessage("prepared system"))
                    .toolContext(Map.of("lookup", true))
                    .build();
            })
            .build();
        java.util.function.Supplier<AgentExecutionLifecycle<Summary>> lifecycle = () -> new AgentExecutionLifecycle<>() {
            public void onStart(AgentRequestContext context) {
                ids.add(context.executionId());
                stages.add("start");
            }

            public void onResult(Summary value) {
                values.add(value);
            }

            public void onComplete() {
                stages.add("complete");
            }

            public void close() {
                stages.add("close");
            }
        };
        assertThat(runtime.entity(request, Summary.class, lifecycle)).isEqualTo(new Summary("found"));
        assertThat(client.entity(request, Summary.class, lifecycle)).isEqualTo(new Summary("found"));
        assertThat(prepared).hasValue(2);
        assertThat(toolCalls).hasValue(2);
        assertThat(values).containsExactly(new Summary("found"), new Summary("found"));
        assertThat(stages).containsExactly("start", "complete", "close", "start", "complete", "close");
        assertThat(ids).hasSize(2).doesNotHaveDuplicates();
    }

    @Test
    void genericEntityPreservesElementTypeAndConversionFailureFailsLifecycle() {
        var model = TestChatModels.create();
        when(model.call(any(Prompt.class))).thenReturn(response("[{\"title\":\"one\"}]"), response("invalid json"),
                response("{\"title\":[]}"));
        var client = factory(properties()).builder("report", ChatClient.builder(model)).build();
        var type = new ParameterizedTypeReference<List<Summary>>() {
        };
        assertThat(client.entity(AgentRequest.of("summarize"), type)).containsExactly(new Summary("one"));
        var stages = new CopyOnWriteArrayList<String>();
        assertThatThrownBy(() -> client.entity(AgentRequest.of("summarize"), Summary.class,
                () -> new AgentExecutionLifecycle<Summary>() {
                    public void onComplete() {
                        stages.add("complete");
                    }

                    public void onError(Throwable error) {
                        stages.add("error");
                    }

                    public void close() {
                        stages.add("close");
                    }
                }))
            .isInstanceOf(AgentExecutionException.class)
            .hasCauseInstanceOf(AgentOutputConversionException.class);
        assertThat(stages).containsExactly("error", "close");
        assertThatThrownBy(() -> client.entity(AgentRequest.of("summarize"), Summary.class))
            .isInstanceOf(AgentExecutionException.class)
            .hasCauseInstanceOf(AgentOutputConversionException.class);
        verify(model, times(3)).call(any(Prompt.class));
    }

    @Test
    void jacksonErrorsOutsideOutputConversionKeepTheirOriginalMeaning() {
        var model = TestChatModels.create();
        var providerError = catchThrowable(() -> new ObjectMapper().readTree("invalid provider payload"));
        var businessError = catchThrowable(() -> new ObjectMapper().readTree("invalid business payload"));
        when(model.call(any(Prompt.class))).thenThrow(providerError).thenReturn(response("{\"title\":\"ok\"}"));
        var client = factory(properties()).builder("report", ChatClient.builder(model)).build();
        var request = AgentRequest.of("summarize");

        assertThatThrownBy(() -> client.entity(request, Summary.class)).isInstanceOf(AgentExecutionException.class)
            .satisfies(error -> assertThat(error.getCause()).isSameAs(providerError));
        assertThatThrownBy(() -> client.entity(request, Summary.class, () -> new AgentExecutionLifecycle<Summary>() {
            public void onResult(Summary value) {
                throw (RuntimeException) businessError;
            }
        })).isInstanceOf(AgentExecutionException.class)
            .satisfies(error -> assertThat(error.getCause()).isSameAs(businessError));
    }

    private AgentProperties properties() {
        return new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
    }

    private AgentClientFactory factory(AgentProperties properties) {
        return new AgentClientFactory(
                new AgentRequestExecutor(input -> List.of(), new ObjectMapper(), properties, ObservationRegistry.NOOP),
                properties);
    }

    private ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    record Summary(String title) {
    }

}
