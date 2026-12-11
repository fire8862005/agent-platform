package quick.start.boot.mdsassistant;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

class MdsPlannerContextTest {

    @Test
    void sendsHistoryUnderThePromptBudgetEvenWhenItExceedsTheUserMessageLimit() throws Exception {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(
                """
                        {"intent":"CAPABILITY_DISCOVERY","capability":"assistant.capabilities","arguments":{},"scope":"NONE","page":null,"reason":null}
                        """)))));
        String question = "助手能查询哪些能力";
        var history = new JdbcMdsConversationStore.Turn("先前查询", "test ".repeat(130) + "历史回答", Instant.EPOCH);

        var reply = business(model, 8192).run(question, () -> "", List.of(history), null, capability -> {
        });

        assertThat(reply.data().capability()).isEqualTo("assistant.capabilities");
        var prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(prompt.capture());
        assertThat(prompt.getValue().getUserMessage().getText()).contains(question);
        assertThat(prompt.getValue().getInstructions()).anySatisfy(message -> {
            assertThat(message.getText()).contains("可用能力", history.question(), history.answer());
        });

    }

    @Test
    void stopsBeforeCallingTheModelWhenTheAssembledInputExceedsTheBudget() {
        var model = mock(ChatModel.class);
        var history = new JdbcMdsConversationStore.Turn("先前查询", "a ".repeat(2000), Instant.EPOCH);
        var business = business(model, 2048);

        assertThatThrownBy(() -> business.run("助手能查询哪些能力", () -> "", List.of(history), null, capability -> {
        })).isInstanceOf(AgentExecutionException.class).rootCause().hasMessageContaining("context budget exceeded");
        verify(model, never()).call(any(Prompt.class));
    }

    @Test
    void unknownProposalFieldsFailInsteadOfBeingSilentlyIgnored() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(
                """
                        {"intent":"BUSINESS_QUERY","capability":"equipment.master","arguments":{"ident":"EQ1"},"scope":"TARGETED","page":null,"reason":null,"executeAnyway":true}
                        """)))));
        assertThatThrownBy(() -> business(model, 8192).run("用户输入", () -> {
            throw new AssertionError("credential must not be issued");
        }, List.of(), null, capability -> {
            throw new AssertionError("authorization must not run");
        })).isInstanceOf(AgentExecutionException.class);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("invalidProtocol")
    void rejectsMalformedRawProtocolBeforeAnyBusinessSideEffects(String json) {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class)))
            .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(json)))));
        assertThatThrownBy(() -> business(model, 8192).run("输入", () -> {
            throw new AssertionError("credentials must not be issued");
        }, List.of(), null, capability -> {
            throw new AssertionError("authorization must not run");
        })).isInstanceOf(AgentExecutionException.class);
    }

    static java.util.stream.Stream<String> invalidProtocol() throws Exception {
        try (var input = MdsPlannerContextTest.class.getResourceAsStream("/mds-proposal-invalid.json")) {
            var cases = new ObjectMapper().readTree(input);
            return java.util.stream.StreamSupport.stream(cases.spliterator(), false)
                .map(tools.jackson.databind.JsonNode::asString)
                .toList()
                .stream();
        }
    }

    static MdsBusinessQuery business(ChatModel model, int contextWindow) {
        when(model.getOptions()).thenReturn(OllamaChatOptions.builder().model("qwen3:1.7b").build());
        var timeout = Duration.ofSeconds(5);
        var properties = new AgentProperties(500, 32000, "", timeout, timeout, timeout);
        var executor = new AgentRequestExecutor(request -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        var app = new MdsAssistant();
        var factory = new AgentClientFactory(executor, properties);
        var planner = app.mdsPlanner(factory, ChatClient.builder(model), contextWindow);
        return app.businessQuery(mock(MdsQueries.class), planner);
    }

}
