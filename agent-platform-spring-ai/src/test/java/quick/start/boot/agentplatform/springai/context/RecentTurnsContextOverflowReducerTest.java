package quick.start.boot.agentplatform.springai.context;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RecentTurnsContextOverflowReducerTest {

    @Test
    void keepsSystemMessagesAndRecentTurnsAsWholeToolExchanges() {
        var system = new SystemMessage("required policy");
        var oldUser = new UserMessage("old question");
        var oldAssistant = new AssistantMessage("old answer");
        var recentUser = new UserMessage("recent question");
        var toolCall = AssistantMessage.builder()
            .content("")
            .toolCalls(List.of(new AssistantMessage.ToolCall("call-1", "function", "lookup", "{}")))
            .build();
        var toolResponse = ToolResponseMessage.builder()
            .responses(List.of(new ToolResponseMessage.ToolResponse("call-1", "lookup", "found")))
            .build();
        var recentAssistant = new AssistantMessage("recent answer");
        var currentUser = new UserMessage("current question");
        List<Message> messages = List.of(system, oldUser, oldAssistant, recentUser, toolCall, toolResponse,
                recentAssistant, currentUser);
        var request = new ContextOverflowRequest(messages, 103, new ContextBudget(120, 10, 8));

        var reduced = new RecentTurnsContextOverflowReducer(2).reduce(request);

        assertThat(reduced).containsExactly(system, recentUser, toolCall, toolResponse, recentAssistant, currentUser);
    }

    @Test
    void leavesMessagesUnchangedWhenTheyAreWithinTheConfiguredTurnWindow() {
        List<Message> messages = List.of(new SystemMessage("policy"), new AssistantMessage("preface"),
                new UserMessage("question"), new AssistantMessage("answer"));
        var request = new ContextOverflowRequest(messages, 103, new ContextBudget(120, 10, 8));

        assertThat(new RecentTurnsContextOverflowReducer(1).reduce(request)).containsExactlyElementsOf(messages);
    }

    @Test
    void requiresAtLeastOneTurn() {
        assertThatThrownBy(() -> new RecentTurnsContextOverflowReducer(0)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("maxTurns");
    }

}
