package quick.start.boot.agentplatform.demo;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentRoutePolicy;
import quick.start.boot.agentplatform.springai.AgentRuntime;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import quick.start.boot.agentplatform.springai.InMemoryAgentRegistry;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class AgentRuntimeRoutingTest {

    @Test
    void routesUsingPerExecutionTrustedContextBeforeDefinitionLookup() {
        var model = TestChatModels.create();
        when(model.call(any(Prompt.class)))
            .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("general answer")))));
        var properties = properties();
        var registry = new InMemoryAgentRegistry();
        registry.register(factory(properties).builder("general", ChatClient.builder(model))
            .toolResolver(ignored -> List.of())
            .evidencePolicy(new EvidencePolicy())
            .build());
        var observed = new AtomicReference<AgentRequest>();
        var contextEvaluations = new java.util.concurrent.atomic.AtomicInteger();
        var runtime = new AgentRuntime(registry, properties, request -> {
            observed.set(request);
            assertThat(request.toolContext()).containsEntry("route", "general");
            return "general";
        });

        var result = runtime.answer(AgentRequest.builder("超出业务范围的问题").agentId("support").toolContextFactory(() -> {
            contextEvaluations.incrementAndGet();
            return java.util.Map.of("route", "general");
        }).build());

        assertThat(result.answer()).isEqualTo("general answer");
        assertThat(observed.get().metadata().agentId()).isEqualTo("support");
        assertThat(contextEvaluations).hasValue(1);
    }

    @Test
    void rejectsEmptyRouteBeforeLookingUpOrCallingAModel() {
        var registry = new InMemoryAgentRegistry();
        var runtime = new AgentRuntime(registry, properties(), request -> " ");

        assertThatThrownBy(() -> runtime.answer(AgentRequest.builder("question").agentId("support").build()))
            .hasMessageContaining("路由必须返回非空 Agent ID");
    }

    private AgentProperties properties() {
        return new AgentProperties(2000, 32000, "", Duration.ofMinutes(3), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
    }

    private AgentClientFactory factory(AgentProperties properties) {
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, properties);
    }

}
