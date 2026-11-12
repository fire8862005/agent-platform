package quick.start.boot.agentplatform.springai.context;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

import static org.assertj.core.api.Assertions.assertThat;

class AgentContextSupportTest {

    @Test
    void configuresApplicationContextAndBudgetWithoutTaskStateModule() {
        ChatModel model = prompt -> {
            assertThat(prompt.getContents()).contains("trusted-case=42", "question");
            return new ChatResponse(List.of(new Generation(new AssistantMessage("answer"))));
        };
        var client = AgentContextSupport
            .configure(ChatClient.builder(model).defaultOptions(ToolCallingChatOptions.builder().maxTokens(10).build()),
                    new ContextBudgetAdvisor(new ContextBudget(100, 10, 10), prompt -> prompt.getContents().length()),
                    ContextSectionSource.of("case", () -> "trusted-case=42"))
            .build();

        assertThat(client.prompt().user("question").call().content()).isEqualTo("answer");
    }

}
