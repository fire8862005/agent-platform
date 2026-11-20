package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentPreparationResult;
import quick.start.boot.agentplatform.springai.AgentRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.*;

class ConversationIdBoundaryTest {

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = { " ", "\t\n", "\u2003" })
    void blankIdentifiersAreRejectedAtEveryPublicEntry(String value) {
        assertThatIllegalArgumentException().isThrownBy(() -> AgentRequest.builder("question").conversationId(value))
            .withMessage("conversationId must not be blank");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> AgentRequest.builder("question").memoryConversationId(value))
            .withMessage("memoryConversationId must not be blank");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> AgentPreparationResult.builder().memoryConversationId(value))
            .withMessage("memoryConversationId must not be blank");
    }

    @Test
    void validIdentifiersRetainTheirExactValue() {
        var request = AgentRequest.builder("question")
            .conversationId(" execution ")
            .memoryConversationId(" memory ")
            .build();
        assertThat(request.metadata().conversationId()).isEqualTo(" execution ");
        assertThat(request.memoryConversationId()).isEqualTo(" memory ");
        assertThat(AgentPreparationResult.builder().memoryConversationId(" prepared ").build().memoryConversationId())
            .isEqualTo(" prepared ");
    }

}
