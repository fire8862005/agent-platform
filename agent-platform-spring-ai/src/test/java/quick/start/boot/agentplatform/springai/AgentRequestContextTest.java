package quick.start.boot.agentplatform.springai;

import java.util.List;
import java.util.Map;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class AgentRequestContextTest {

    private final AgentRequestContext execution = new AgentRequestContext("execution", ignored -> List.of(),
            new ObjectMapper());

    @Test
    void resolvesExecutionFromAdvisorRequestContextFirst() {
        var request = request(ToolCallingChatOptions.builder().toolContext(Map.of("other", "value")).build()).mutate()
            .context(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution)
            .build();

        assertThat(AgentRequestContext.from(request)).isSameAs(execution);
    }

    @Test
    void fallsBackToToolContextWhenAdvisorRequestContextIsMissing() {
        var options = ToolCallingChatOptions.builder()
            .toolContext(Map.of(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution))
            .build();

        assertThat(AgentRequestContext.from(request(options))).isSameAs(execution);
    }

    @Test
    void rejectsMissingExecutionWhenToolContextIsNull() {
        var options = ToolCallingChatOptions.builder().toolContext(null).build();

        assertThatIllegalStateException().isThrownBy(() -> AgentRequestContext.from(request(options)))
            .withMessage("请求中没有 AgentRequestContext");
    }

    private ChatClientRequest request(ToolCallingChatOptions options) {
        return new ChatClientRequest(new Prompt(new UserMessage("question"), options), Map.of());
    }

}
