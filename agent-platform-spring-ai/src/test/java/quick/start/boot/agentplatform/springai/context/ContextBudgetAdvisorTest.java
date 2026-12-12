package quick.start.boot.agentplatform.springai.context;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.content.Media;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.util.MimeTypeUtils;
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

    @Test
    void overflowRequestIsImmutableAndMustExceedTheConfiguredLimit() {
        var budget = new ContextBudget(60, 10, 10);
        var currentRequest = new UserMessage("question");
        List<Message> messages = new ArrayList<>(List.of(currentRequest));
        var overflow = new ContextOverflowRequest(messages, 41, budget);
        messages.clear();

        assertThat(overflow.messages()).containsExactly(currentRequest);
        assertThatThrownBy(() -> overflow.messages().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new ContextOverflowRequest(List.of(currentRequest), budget.inputLimit(), budget))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("must exceed the input limit");
    }

    @Test
    void rejectsMissingOrOutOfRangeMaxTokens() {
        var model = new RecordingModel();
        var advisor = new ContextBudgetAdvisor(new ContextBudget(60, 10, 10), prompt -> 5);

        ChatModel modelWithoutDefaultOptions = prompt -> new ChatResponse(
                List.of(new Generation(new AssistantMessage("done"))));
        var withoutMaxTokens = ChatClient.builder(modelWithoutDefaultOptions).defaultAdvisors(advisor).build();
        assertThatThrownBy(() -> withoutMaxTokens.prompt().user("question").call().content())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("maxTokens");

        var nonPositive = ChatClient.builder(model)
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(0))
            .defaultAdvisors(advisor)
            .build();
        assertThatThrownBy(() -> nonPositive.prompt().user("question").call().content())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("reserved output");

        var exceedsReserved = ChatClient.builder(model)
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(11))
            .defaultAdvisors(advisor)
            .build();
        assertThatThrownBy(() -> exceedsReserved.prompt().user("question").call().content())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("reserved output");

        assertThat(model.prompts).isEmpty();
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

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void invokesOverflowReducerOnlyWhenThePromptStillExceedsBudget(boolean streaming) {
        var model = new RecordingModel();
        var reducerCalls = new AtomicInteger();
        var currentRequest = new UserMessage("latest request");
        var options = ToolCallingChatOptions.builder().maxTokens(10);
        var promptOptions = options.build();
        var client = ChatClient.builder(model)
            .defaultOptions(options)
            .defaultAdvisors(new ContextBudgetAdvisor(new ContextBudget(60, 10, 10),
                    prompt -> prompt.getInstructions().stream().mapToLong(message -> message.getText().length()).sum())
                .withOverflowReducer(overflow -> {
                    reducerCalls.incrementAndGet();
                    var messages = overflow.messages();
                    return List.of(messages.get(messages.size() - 1));
                }))
            .build();

        assertThat(invoke(client, streaming)).isEqualTo("done");
        assertThat(reducerCalls).hasValue(0);

        var longConversation = new Prompt(List.of(new UserMessage("old question ".repeat(10)),
                new AssistantMessage("old answer ".repeat(10)), currentRequest), promptOptions);
        var request = client.prompt(longConversation);
        var answer = streaming ? String.join("", request.stream().content().collectList().block())
                : request.call().content();

        assertThat(answer).isEqualTo("done");
        assertThat(reducerCalls).hasValue(1);
        assertThat(model.prompts.get(1).getInstructions()).containsExactly(currentRequest);
        assertThat(model.prompts.get(1).getOptions().getMaxTokens()).isEqualTo(10);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void appliesRecentTurnsReducerBeforeSyncAndStreamingModelCalls(boolean streaming) {
        var model = new RecordingModel();
        var client = ChatClient.builder(model)
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(10))
            .defaultAdvisors(new ContextBudgetAdvisor(new ContextBudget(60, 10, 10),
                    prompt -> prompt.getInstructions().stream().mapToLong(message -> message.getText().length()).sum())
                .withOverflowReducer(new RecentTurnsContextOverflowReducer(1)))
            .build();
        var currentRequest = new UserMessage("current request");
        var prompt = new Prompt(List.of(new UserMessage("old request ".repeat(10)),
                new AssistantMessage("old answer ".repeat(10)), currentRequest),
                ToolCallingChatOptions.builder().maxTokens(10).build());

        var answer = streaming ? String.join("", client.prompt(prompt).stream().content().collectList().block())
                : client.prompt(prompt).call().content();
        assertThat(answer).isEqualTo("done");

        assertThat(model.prompts).singleElement()
            .satisfies(actual -> assertThat(actual.getInstructions()).containsExactly(currentRequest));
    }

    @Test
    void rejectsOverflowReducerThatDropsTheCurrentUserMessage() {
        var model = new RecordingModel();
        var options = ToolCallingChatOptions.builder().maxTokens(10);
        var promptOptions = options.build();
        var client = ChatClient.builder(model)
            .defaultOptions(options)
            .defaultAdvisors(new ContextBudgetAdvisor(new ContextBudget(60, 10, 10),
                    prompt -> prompt.getInstructions().stream().mapToLong(message -> message.getText().length()).sum())
                .withOverflowReducer(ignored -> List.of()))
            .build();

        assertThatThrownBy(
                () -> client.prompt(new Prompt(List.of(new UserMessage("question ".repeat(10))), promptOptions))
                    .call()
                    .content())
            .hasMessageContaining("preserve the current user message");

        assertThat(model.prompts).isEmpty();
    }

    @Test
    void skipsOverflowReducerWhenOmittableSectionsBringThePromptWithinBudget() {
        var model = new RecordingModel();
        var reducerCalls = new AtomicInteger();
        var client = ChatClient.builder(model)
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(10))
            .defaultAdvisors(
                    new ContextAssemblyAdvisor(List.of(ContextSectionSource.of("required", () -> "keep"),
                            ContextSectionSource.of("optional", () -> "discard ".repeat(20)).omittableUnderBudget(1))),
                    new ContextBudgetAdvisor(new ContextBudget(60, 10, 10),
                            prompt -> prompt.getInstructions()
                                .stream()
                                .mapToLong(message -> message.getText().length())
                                .sum())
                        .withOverflowReducer(overflow -> {
                            reducerCalls.incrementAndGet();
                            return overflow.messages();
                        }))
            .build();

        assertThat(client.prompt().user("question").call().content()).isEqualTo("done");

        assertThat(reducerCalls).hasValue(0);
        assertThat(model.prompts.getFirst().getInstructions().toString()).contains("keep").doesNotContain("discard");
    }

    @Test
    void rejectsPromptThatRemainsOverBudgetAfterReduction() {
        var model = new RecordingModel();
        var reducerCalls = new AtomicInteger();
        var decisions = new ArrayList<ContextBudgetDecision>();
        var client = ChatClient.builder(model)
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(10))
            .defaultAdvisors(new ContextBudgetAdvisor(new ContextBudget(60, 10, 10),
                    prompt -> prompt.getInstructions().stream().mapToLong(message -> message.getText().length()).sum())
                .withOverflowReducer(overflow -> {
                    reducerCalls.incrementAndGet();
                    return overflow.messages();
                })
                .withDecisionObserver(decisions::add))
            .build();

        assertThatThrownBy(() -> client.prompt().user("question ".repeat(10)).call().content())
            .hasMessageContaining("context budget exceeded");

        assertThat(reducerCalls).hasValue(1);
        assertThat(model.prompts).isEmpty();
        assertThat(decisions).singleElement().satisfies(decision -> assertThat(decision.accepted()).isFalse());
    }

    @Test
    void textTokensMatchesTextPromptTokenEstimatorRejectsOverflowAndMediaAndChainsModifiers() {
        var model = new RecordingModel();
        var decisionsFromFactory = new ArrayList<ContextBudgetDecision>();
        var decisionsFromManual = new ArrayList<ContextBudgetDecision>();
        var budget = new ContextBudget(128, 32, 32);

        var viaThreeArgs = ContextBudgetAdvisor.textTokens(128, 32, 32).withDecisionObserver(decisionsFromFactory::add);
        var viaManual = new ContextBudgetAdvisor(budget, new TextPromptTokenEstimator(new JTokkitTokenCountEstimator()),
                decisionsFromManual::add);

        var options = ToolCallingChatOptions.builder().maxTokens(32);
        ChatClient.builder(model)
            .defaultOptions(options)
            .defaultAdvisors(viaThreeArgs)
            .build()
            .prompt()
            .user("Estimate this standard refund policy question accurately.")
            .call()
            .content();
        ChatClient.builder(model)
            .defaultOptions(options)
            .defaultAdvisors(viaManual)
            .build()
            .prompt()
            .user("Estimate this standard refund policy question accurately.")
            .call()
            .content();
        assertThat(decisionsFromFactory).containsExactlyElementsOf(decisionsFromManual);

        // Exceeding input limit -> zero model calls
        var overflowModel = new RecordingModel();
        var tinyBudget = ContextBudgetAdvisor.textTokens(new ContextBudget(40, 10, 20));
        var tinyClient = ChatClient.builder(overflowModel)
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(10))
            .defaultAdvisors(tinyBudget)
            .build();
        assertThatThrownBy(() -> tinyClient.prompt().user("token ".repeat(40)).call().content())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("context budget exceeded");
        assertThat(overflowModel.prompts).isEmpty();

        // Media rejected by text-only estimator
        var mediaMessage = UserMessage.builder()
            .text("describe image")
            .media(Media.builder()
                .mimeType(MimeTypeUtils.IMAGE_PNG)
                .data(new ByteArrayResource(new byte[] { 1 }))
                .build())
            .build();
        assertThatThrownBy(() -> tinyClient.prompt().messages(mediaMessage).call().content())
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(overflowModel.prompts).isEmpty();

        // Chaining withOverflowReducer and withDecisionObserver in both orders preserves
        // the other
        var obsA = new ArrayList<ContextBudgetDecision>();
        var obsB = new ArrayList<ContextBudgetDecision>();
        var reducerACalls = new AtomicInteger();
        var reducerBCalls = new AtomicInteger();
        ContextOverflowReducer reducerA = overflow -> {
            reducerACalls.incrementAndGet();
            var msgs = overflow.messages();
            return List.of(msgs.get(msgs.size() - 1));
        };
        ContextOverflowReducer reducerB = overflow -> {
            reducerBCalls.incrementAndGet();
            var msgs = overflow.messages();
            return List.of(msgs.get(msgs.size() - 1));
        };
        var chain1 = ContextBudgetAdvisor.textTokens(60, 10, 10)
            .withDecisionObserver(obsA::add)
            .withOverflowReducer(reducerA);
        var chain2 = ContextBudgetAdvisor.textTokens(60, 10, 10)
            .withOverflowReducer(reducerA)
            .withOverflowReducer(reducerB)
            .withDecisionObserver(obsA::add)
            .withDecisionObserver(obsB::add);
        var current = new UserMessage("hi");
        var bigPrompt = new Prompt(List.of(new UserMessage("history ".repeat(40)), current),
                ToolCallingChatOptions.builder().maxTokens(10).build());
        ChatClient.builder(new RecordingModel())
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(10))
            .defaultAdvisors(chain1)
            .build()
            .prompt(bigPrompt)
            .call()
            .content();
        ChatClient.builder(new RecordingModel())
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(10))
            .defaultAdvisors(chain2)
            .build()
            .prompt(bigPrompt)
            .call()
            .content();
        assertThat(reducerACalls).hasValue(1);
        assertThat(reducerBCalls).hasValue(1);
        assertThat(obsA).hasSize(1);
        assertThat(obsB).hasSize(1);

        assertThatThrownBy(() -> ContextBudgetAdvisor.textTokens(60, 10, 10).withOverflowReducer(null))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ContextBudgetAdvisor.textTokens(60, 10, 10).withDecisionObserver(null))
            .isInstanceOf(NullPointerException.class);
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
