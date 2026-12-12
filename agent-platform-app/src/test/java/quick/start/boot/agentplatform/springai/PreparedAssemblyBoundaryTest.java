package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.demo.TestChatModels;
import tools.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PreparedAssemblyBoundaryTest {

    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2, 3, 4 })
    void customRequestSpecsAcceptOnlyPreparationWithoutNativeSlots(int slot) {
        var spec = mock(ChatClient.ChatClientRequestSpec.class, RETURNS_SELF);
        var client = mock(ChatClient.class);
        when(client.prompt()).thenReturn(spec);
        var builder = AgentPreparationResult.builder();
        switch (slot) {
            case 1 -> builder.system(new SystemMessage("prepared"));
            case 2 -> builder.user(new UserMessage("prepared"));
            case 3 -> builder.options(ChatOptions.builder().temperature(0.5).build());
            case 4 -> builder.advisors(List.of(mock(Advisor.class)));
            default -> {
            }
        }
        var result = builder.build();
        var config = new AgentClientConfig("custom", client, ignored -> List.of(), new EvidencePolicy(),
                AgentExecutionPolicy.INHERIT, null, null, null, null, null, null);
        var request = AgentRequest.builder("question").prepare((input, context) -> result).build();
        var execution = new AgentRequestContext("custom", ignored -> List.of(), new ObjectMapper());
        if (slot == 0) {
            assertThat(PreparedRequestAssembly.assemble(config, request, execution)).isSameAs(spec);
        }
        else {
            assertThatIllegalArgumentException()
                .isThrownBy(() -> PreparedRequestAssembly.assemble(config, request, execution))
                .withMessageContaining("unsupported ChatClient request implementation");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void replacingOneSlotRendersTheRetainedSlotAndKeepsPreparedBracesLiteral(boolean replaceSystem) {
        var model = TestChatModels.create();
        var captured = new AtomicReference<Prompt>();
        var response = new ChatResponse(List.of(new Generation(new AssistantMessage("answer"))));
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            captured.set(invocation.getArgument(0));
            return response;
        });
        var config = new AgentClientConfig("native", ChatClient.builder(model).build(), ignored -> List.of(),
                new EvidencePolicy(), AgentExecutionPolicy.INHERIT, null, null, null, null, null, null);
        var result = replaceSystem
                ? AgentPreparationResult.builder().system(new SystemMessage("prepared {literal}")).build()
                : AgentPreparationResult.builder().user(new UserMessage("prepared {literal}")).build();
        var request = AgentRequest.builder("question")
            .configure(prompt -> prompt.system(
                    spec -> spec.text(replaceSystem ? "system {missing}" : "system {value}").param("value", "rendered"))
                .user(spec -> spec.text(replaceSystem ? "user {value}" : "user {missing}").param("value", "rendered")))
            .prepare((input, context) -> result)
            .build();
        var execution = new AgentRequestContext("native", ignored -> List.of(), new ObjectMapper());
        PreparedRequestAssembly.assemble(config, request, execution).call().chatClientResponse();
        assertThat(captured.get().getSystemMessage().getText())
            .isEqualTo(replaceSystem ? "prepared {literal}" : "system rendered");
        assertThat(captured.get().getUserMessage().getText())
            .isEqualTo(replaceSystem ? "user rendered" : "prepared {literal}");
    }

}
