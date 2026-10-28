package com.example.agentplatform.demo;

import com.example.agentplatform.springai.AgentChatService;
import com.example.agentplatform.springai.AgentRequestExecutor;
import com.example.agentplatform.springai.AgentExecutionException;
import com.example.agentplatform.springai.AgentToolResolver;
import com.example.agentplatform.springai.AnswerEvidenceStatus;
import com.example.agentplatform.springai.EvidencePolicy;
import com.example.agentplatform.springai.config.AgentProperties;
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
        ChatClient client = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec request = mock(ChatClient.ChatClientRequestSpec.class,
                org.mockito.Answers.RETURNS_SELF);
        ChatClient.CallResponseSpec call = mock(ChatClient.CallResponseSpec.class);
        ToolCallback customer = tool("crm.customer.query");
        ToolCallback order = tool("oms.order.query");
        AtomicReference<ToolCallback[]> selected = new AtomicReference<>();

        when(client.prompt()).thenReturn(request);
        when(request.toolCallbacks(any(ToolCallback[].class))).thenAnswer(invocation -> {
            selected.set((ToolCallback[]) invocation.getRawArguments()[0]);
            return request;
        });
        when(request.call()).thenReturn(call);
        when(call.content()).thenReturn("模型摘要");

        AgentToolResolver resolver = toolRequest -> {
            assertThat(toolRequest.message()).isEqualTo("查询客户 C1001");
            assertThat(toolRequest.context()).containsEntry("tenant", "tenant-a");
            return List.of(customer);
        };
        var properties = new AgentProperties(2000, Duration.ofSeconds(5), Duration.ofMinutes(3), 32000, "测试",
                Duration.ZERO);
        var executor = new AgentRequestExecutor(resolver, new ObjectMapper(), properties, ObservationRegistry.NOOP);
        var agent = new AgentChatService(client, executor, properties, new EvidencePolicy());

        var result = agent.answer("查询客户 C1001", Map.of("tenant", "tenant-a"));

        assertThat(result.evidenceStatus()).isEqualTo(AnswerEvidenceStatus.NO_TOOL_EVIDENCE);
        assertThat(selected.get()).hasSize(1);
        assertThat(selected.get()[0].getToolDefinition().name()).isEqualTo("crm.customer.query");
        assertThat(order.getToolDefinition().name()).isEqualTo("oms.order.query");
    }

    @Test
    void duplicateToolNamesFailClosedBeforeCallingTheModel() {
        ChatClient client = mock(ChatClient.class);
        ToolCallback customer = tool("crm.customer.query");
        var properties = new AgentProperties(2000, Duration.ofSeconds(5), Duration.ofMinutes(3), 32000, "测试",
                Duration.ZERO);
        var executor = new AgentRequestExecutor(request -> List.of(customer, customer), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        var agent = new AgentChatService(client, executor, properties, new EvidencePolicy());

        assertThatThrownBy(() -> agent.answer("查询", Map.of())).isInstanceOf(AgentExecutionException.class)
            .hasCauseInstanceOf(IllegalArgumentException.class);
    }

    private static ToolCallback tool(String name) {
        ToolCallback callback = mock(ToolCallback.class);
        when(callback.getToolDefinition())
            .thenReturn(ToolDefinition.builder().name(name).description(name).inputSchema("{}").build());
        return callback;
    }

}
