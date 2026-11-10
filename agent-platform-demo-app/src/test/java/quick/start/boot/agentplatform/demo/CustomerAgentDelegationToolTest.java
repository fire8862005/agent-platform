package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRequestContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CustomerAgentDelegationToolTest {

    private final CustomerAgentDelegationTool tool = new CustomerAgentDelegationTool(new ObjectMapper());

    @ParameterizedTest
    @ValueSource(strings = { "not-json", "null", "{}", "{\"customerId\":null}", "{\"customerId\":\" \"}" })
    void invalidArgumentsCannotStartAChildCall(String input) {
        assertThatThrownBy(() -> tool.call(input, new ToolContext(Map.of())))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void delegationKeepsTheFixedTargetAndReturnsTheChildAnswer() {
        var context = mock(AgentRequestContext.class);
        when(context.callAgent(any(AgentRequest.class))).thenReturn(ChatClientResponse.builder()
            .chatResponse(new ChatResponse(List.of(new Generation(new AssistantMessage("customer summary")))))
            .build());

        var result = tool.call("{\"customerId\":\"C1001\"}",
                new ToolContext(Map.of(AgentRequestContext.ADVISOR_CONTEXT_KEY, context)));

        assertThat(result).isEqualTo("customer summary");
        var request = ArgumentCaptor.forClass(AgentRequest.class);
        verify(context).callAgent(request.capture());
        assertThat(request.getValue().metadata().agentId()).isEqualTo("customer");
        assertThat(request.getValue().message()).isEqualTo("使用工具查询客户 C1001");
        assertThat(request.getValue().toolContext()).isEmpty();
        assertThat(request.getValue().memoryConversationId()).isNull();
        assertThatThrownBy(() -> tool.call("{\"customerId\":\"C1001\"}")).isInstanceOf(IllegalStateException.class);
    }

}
