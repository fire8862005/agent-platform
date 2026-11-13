package quick.start.boot.agentplatform.demo;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.document.Document;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import quick.start.boot.agentplatform.springai.context.ContextBudget;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContextBudgetTest {

    private static final ContextBudget BUDGET = new ContextBudget(1000, 100, 100);

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void rejectsMemoryAndRetrievalContentBeforeTheModel(boolean streaming) {
        var model = new RecordingModel();
        var memory = MessageWindowChatMemory.builder().build();
        memory.add("conversation", List.of(new UserMessage("history ".repeat(150))));
        var rag = RetrievalAugmentationAdvisor.builder()
            .documentRetriever(query -> List.of(new Document("reference ".repeat(150))))
            .build();
        var client = client(model).defaultAdvisors(MessageChatMemoryAdvisor.builder(memory).build(), rag).build();
        assertThatThrownBy(() -> invoke(client.prompt()
            .user("question")
            .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, "conversation")), streaming)).satisfies(error -> {
                Throwable cause = error;
                while (cause.getCause() != null)
                    cause = cause.getCause();
                assertThat(cause).hasMessageContaining("context budget exceeded");
            });
        assertThat(model.prompts).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void defaultSpringAi2ToolLoopChecksTheBudgetOnEveryModelRound(boolean streaming) {
        var model = new RecordingModel();
        var calls = new AtomicInteger();
        var client = client(model).build();
        assertThatThrownBy(() -> invoke(client.prompt()
            .user("lookup")
            .options(
                    ToolCallingChatOptions.builder().maxTokens(100).toolCallbacks(tool(calls, "result ".repeat(1000)))),
                streaming))
            .hasMessageContaining("context budget exceeded");
        assertThat(calls).hasValue(1);
        assertThat(model.prompts).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void rejectsTheNextToolRoundWithoutSendingTheHugeResultToTheModel(boolean streaming) {
        var model = new RecordingModel();
        var calls = new AtomicInteger();
        var client = client(model).defaultAdvisors(ToolCallingAdvisor.builder().build()).build();
        assertThatThrownBy(
                () -> invoke(client.prompt().user("lookup").tools(tool(calls, "result ".repeat(1000))), streaming))
            .hasMessageContaining("context budget exceeded");
        assertThat(calls).hasValue(1);
        assertThat(model.prompts).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void keepsTheNativeToolLoopWhenTheRequestFits(boolean streaming) {
        var model = new RecordingModel();
        var calls = new AtomicInteger();
        var client = client(model).defaultAdvisors(ToolCallingAdvisor.builder().build()).build();
        assertThat(invoke(client.prompt().user("lookup").tools(tool(calls, "small result")), streaming))
            .contains("done");
        assertThat(calls).hasValue(1);
        assertThat(model.prompts).hasSize(2);
        assertThat(model.prompts.getLast().getInstructions().toString()).contains("small result");
    }

    @Test
    void rejectsUnboundedOutput() {
        var model = new RecordingModel();
        var client = client(model).build();
        assertThatThrownBy(
                () -> client.prompt().user("question").options(ChatOptions.builder().maxTokens(101)).call().content())
            .hasMessageContaining("reserved output");
        assertThat(model.prompts).isEmpty();
    }

    @Test
    void acceptsTheExactLimitAndRejectsTheNextToken() {
        var model = new RecordingModel();
        var client = ChatClient.builder(model)
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(100))
            .defaultAdvisors(new ContextBudgetAdvisor(BUDGET, prompt -> prompt.getUserMessage().getText().length()))
            .build();
        assertThat(client.prompt().user("x".repeat(800)).call().content()).isEqualTo("done");
        assertThatThrownBy(() -> client.prompt().user("x".repeat(801)).call().content())
            .hasMessageContaining("context budget exceeded");
        assertThat(model.prompts).hasSize(1);
    }

    @Test
    void rejectsMissingOrNonpositiveOutputAndNegativeEstimates() {
        var model = new RecordingModel();
        var client = ChatClient.builder(model).defaultAdvisors(new ContextBudgetAdvisor(BUDGET, prompt -> 0)).build();
        assertThatThrownBy(() -> client.prompt().user("question").call().content())
            .hasMessageContaining("explicit maxTokens");
        assertThatThrownBy(
                () -> client.prompt().user("question").options(ChatOptions.builder().maxTokens(0)).call().content())
            .hasMessageContaining("reserved output");
        var invalid = ChatClient.builder(model)
            .defaultOptions(ChatOptions.builder().maxTokens(100))
            .defaultAdvisors(new ContextBudgetAdvisor(BUDGET, prompt -> -1))
            .build();
        assertThatThrownBy(() -> invalid.prompt().user("question").call().content())
            .hasMessageContaining("negative input");
        assertThat(model.prompts).isEmpty();
    }

    @Test
    void validatesBudgetShapeIncludingOverflow() {
        assertThatThrownBy(() -> new ContextBudget(0, 1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ContextBudget(100, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ContextBudget(100, 1, -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ContextBudget(100, 50, 50)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ContextBudget(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(new ContextBudget(2, 1, 0).inputLimit()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void acceptsTheSmallestOutputReservationAndAZeroInputEstimate(boolean streaming) {
        var model = new RecordingModel();
        var client = ChatClient.builder(model)
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(1))
            .defaultAdvisors(new ContextBudgetAdvisor(BUDGET, prompt -> 0))
            .build();
        assertThat(invoke(client.prompt().user("question"), streaming)).isEqualTo("done");
        assertThat(model.prompts).hasSize(1);
    }

    private ChatClient.Builder client(RecordingModel model) {
        return ChatClient.builder(model)
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(100))
            .defaultAdvisors(new ContextBudgetAdvisor(BUDGET, prompt -> prompt.getInstructions().toString().length()));
    }

    private String invoke(ChatClient.ChatClientRequestSpec request, boolean streaming) {
        return streaming ? String.join("", request.stream().content().collectList().block()) : request.call().content();
    }

    private ToolCallback tool(AtomicInteger calls, String result) {
        return new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("lookup").description("Read reference").inputSchema("{}").build();
            }

            public String call(String input) {
                calls.incrementAndGet();
                return result;
            }
        };
    }

    private static final class RecordingModel implements ChatModel {

        public ToolCallingChatOptions getOptions() {
            return ToolCallingChatOptions.builder().build();
        }

        private final List<Prompt> prompts = new ArrayList<>();

        public ChatResponse call(Prompt prompt) {
            prompts.add(prompt);
            var options = (ToolCallingChatOptions) prompt.getOptions();
            var message = prompts.size() == 1 && options.getToolCallbacks() != null
                    && !options.getToolCallbacks().isEmpty()
                            ? AssistantMessage.builder()
                                .content("")
                                .toolCalls(
                                        List.of(new AssistantMessage.ToolCall("lookup-1", "function", "lookup", "{}")))
                                .build()
                            : new AssistantMessage("done");
            return new ChatResponse(List.of(new Generation(message)));
        }

        public Flux<ChatResponse> stream(Prompt prompt) {
            return Flux.defer(() -> Flux.just(call(prompt)));
        }

    }

}
