package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentToolResolver;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AgentToolResolverTest {

    @Test
    void resolverSelectsToolsFromQuestionAndTrustedContextForOneRequest() {
        var model = mock(org.springframework.ai.chat.model.ChatModel.class);
        var client = ChatClient.builder(model).build();
        ToolCallback customer = tool("crm.customer.query");
        ToolCallback order = tool("oms.order.query");
        AtomicReference<List<ToolCallback>> selected = new AtomicReference<>();
        when(model.call(any(org.springframework.ai.chat.prompt.Prompt.class))).thenAnswer(invocation -> {
            org.springframework.ai.chat.prompt.Prompt prompt = invocation.getArgument(0);
            selected.set(((org.springframework.ai.model.tool.ToolCallingChatOptions) prompt.getOptions())
                .getToolCallbacks());
            return new org.springframework.ai.chat.model.ChatResponse(
                    List.of(new org.springframework.ai.chat.model.Generation(
                            new org.springframework.ai.chat.messages.AssistantMessage("模型摘要"))));
        });

        AgentToolResolver resolver = toolRequest -> {
            assertThat(toolRequest.message()).isEqualTo("查询客户 C1001");
            assertThat(toolRequest.context()).containsEntry("tenant", "tenant-a");
            return List.of(customer);
        };
        var properties = new AgentProperties(2000, 32000, "测试", Duration.ofMinutes(3), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(resolver, new ObjectMapper(), properties, ObservationRegistry.NOOP);
        var agent = new AgentClientFactory(executor, properties).create(AgentDefinition.builder("test", client)
            .toolResolver(resolver)
            .evidencePolicy(new EvidencePolicy())
            .build());

        var result = agent.answer(AgentRequest.builder("查询客户 C1001").toolContext(Map.of("tenant", "tenant-a")).build());

        assertThat(result.evidenceStatus()).isEqualTo(AnswerEvidenceStatus.NO_SOURCE);
        assertThat(selected.get()).hasSize(1);
        assertThat(selected.get().getFirst().getToolDefinition().name()).isEqualTo("crm.customer.query");
        assertThat(order.getToolDefinition().name()).isEqualTo("oms.order.query");
    }

    @Test
    void duplicateToolNamesFailClosedBeforeCallingTheModel() {
        var model = mock(org.springframework.ai.chat.model.ChatModel.class);
        var client = ChatClient.builder(model).build();
        ToolCallback customer = tool("crm.customer.query");
        var properties = new AgentProperties(2000, 32000, "测试", Duration.ofMinutes(3), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(request -> List.of(customer, customer), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        var agent = new AgentClientFactory(executor, properties).create(AgentDefinition.builder("test", client)
            .toolResolver(request -> List.of(customer, customer))
            .evidencePolicy(new EvidencePolicy())
            .build());

        assertThatThrownBy(() -> agent.answer(AgentRequest.builder("查询").build()))
            .isInstanceOf(AgentExecutionException.class)
            .hasCauseInstanceOf(IllegalArgumentException.class);
        org.mockito.Mockito.verify(model, org.mockito.Mockito.never())
            .call(any(org.springframework.ai.chat.prompt.Prompt.class));
    }

    private static ToolCallback tool(String name) {
        ToolCallback callback = mock(ToolCallback.class);
        when(callback.getToolDefinition())
            .thenReturn(ToolDefinition.builder().name(name).description(name).inputSchema("{}").build());
        return callback;
    }

}
