package quick.start.boot.agentplatform.springai.context;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContextBudgetAdvisorTest {

    @Test
    void rejectsNegativeSectionPriority() {
        var source = ContextSectionSource.of("hint", () -> "text");

        assertThatThrownBy(() -> source.omittableUnderBudget(-1)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("priority must not be negative");
    }

    @org.junit.jupiter.api.Test
    void rejectsNegativeInputEstimate() {
        var model = new RecordingModel();
        var client = ChatClient.builder(model)
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(10))
            .defaultAdvisors(new ContextBudgetAdvisor(new ContextBudget(60, 10, 10), prompt -> -1))
            .build();

        assertThatThrownBy(() -> client.prompt().user("question").call().content())
            .hasMessageContaining("negative input token estimate");

        assertThat(model.prompts).isEmpty();
    }

    @org.junit.jupiter.api.Test
    void requiresManagedToolLoopWhenToolsAreConfigured() {
        var model = new RecordingModel();
        var client = ChatClient.builder(model)
            .defaultAdvisors(new ContextAssemblyAdvisor(List.of()))
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(10))
            .build();

        assertThatThrownBy(() -> client.prompt().user("lookup").tools(tool()).call().content())
            .hasMessageContaining("requires ToolCallingAdvisor");

        assertThat(model.prompts).isEmpty();
    }

    @org.junit.jupiter.api.Test
    void rejectsBlankSectionsFromAnApplicationSource() {
        var model = new RecordingModel();
        var client = ChatClient.builder(model)
            .defaultAdvisors(new ContextAssemblyAdvisor(List.of(ContextSectionSource.of("hint", () -> "  "))))
            .build();

        assertThatThrownBy(() -> client.prompt().user("question").call().content())
            .hasMessageContaining("context section must not be blank: hint");

        assertThat(model.prompts).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void omitsOnlyExplicitlyEligibleSectionsByPriorityAndReportsTheDecision(boolean streaming) {
        var model = new RecordingModel();
        var decisions = new ArrayList<ContextBudgetDecision>();
        var client = client(model,
                List.of(ContextSectionSource.of("required-state", () -> "must keep"),
                        ContextSectionSource.of("low-priority-hint", () -> "optional low").omittableUnderBudget(1),
                        ContextSectionSource.of("high-priority-hint", () -> "optional high").omittableUnderBudget(2)),
                decisions);

        assertThat(invoke(client, streaming)).isEqualTo("done");

        var modelInput = model.prompts.getFirst().getInstructions().toString();
        assertThat(modelInput).contains("must keep", "optional high").doesNotContain("optional low");
        assertThat(decisions)
            .containsExactly(new ContextBudgetDecision(42, 30, 40, List.of("low-priority-hint"), true));
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void protectsRequiredSectionsAndRejectsWhenOptionalSectionsAreInsufficient(boolean streaming) {
        var model = new RecordingModel();
        var decisions = new ArrayList<ContextBudgetDecision>();
        var client = client(model, List.of(ContextSectionSource.of("required-state", () -> "critical ".repeat(10)),
                ContextSectionSource.of("optional-hint", () -> "short").omittableUnderBudget(1)), decisions);

        assertThatThrownBy(() -> invoke(client, streaming)).satisfies(this::assertBudgetExceeded);

        assertThat(model.prompts).isEmpty();
        assertThat(decisions).containsExactly(new ContextBudgetDecision(103, 98, 40, List.of("optional-hint"), false));
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void keepsOmittableSectionsWhenThePromptAlreadyFits(boolean streaming) {
        var model = new RecordingModel();
        var decisions = new ArrayList<ContextBudgetDecision>();
        var client = client(model,
                List.of(ContextSectionSource.of("recent-hint", () -> "optional hint").omittableUnderBudget(1)),
                decisions);

        assertThat(invoke(client, streaming)).isEqualTo("done");

        assertThat(model.prompts.getFirst().getInstructions().toString()).contains("optional hint");
        assertThat(decisions).containsExactly(new ContextBudgetDecision(21, 21, 40, List.of(), true));
    }

    private ChatClient client(RecordingModel model, List<ContextSectionSource> sources,
            List<ContextBudgetDecision> decisions) {
        return ChatClient.builder(model)
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(10))
            .defaultAdvisors(new ContextAssemblyAdvisor(sources), new ContextBudgetAdvisor(
                    new ContextBudget(60, 10, 10),
                    prompt -> prompt.getInstructions().stream().mapToLong(message -> message.getText().length()).sum(),
                    decisions::add))
            .build();
    }

    private String invoke(ChatClient client, boolean streaming) {
        var request = client.prompt().user("question");
        return streaming ? String.join("", request.stream().content().collectList().block()) : request.call().content();
    }

    private void assertBudgetExceeded(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null)
            cause = cause.getCause();
        assertThat(cause).hasMessageContaining("context budget exceeded");
    }

    private ToolCallback tool() {
        return new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("lookup").description("Read a value").inputSchema("{}").build();
            }

            public String call(String input) {
                return "value";
            }
        };
    }

    private static final class RecordingModel implements ChatModel {

        private final List<Prompt> prompts = new ArrayList<>();

        public ChatOptions getOptions() {
            return ToolCallingChatOptions.builder().maxTokens(10).build();
        }

        public ChatResponse call(Prompt prompt) {
            prompts.add(prompt);
            return new ChatResponse(List.of(new Generation(new AssistantMessage("done"))));
        }

        public Flux<ChatResponse> stream(Prompt prompt) {
            return Flux.defer(() -> Flux.just(call(prompt)));
        }

    }

}
