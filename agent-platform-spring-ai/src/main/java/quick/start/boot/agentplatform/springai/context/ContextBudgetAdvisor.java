package quick.start.boot.agentplatform.springai.context;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import reactor.core.publisher.Flux;

/** 显式启用的最终输入检查；放在记忆、RAG 和原生工具循环之后。 */
public final class ContextBudgetAdvisor implements CallAdvisor, StreamAdvisor {

    public static final int DEFAULT_ORDER = Integer.MAX_VALUE - 100;

    private final ContextBudget budget;

    private final ToLongFunction<Prompt> estimator;

    private final Consumer<ContextBudgetDecision> decisionObserver;

    public ContextBudgetAdvisor(ContextBudget budget, ToLongFunction<Prompt> estimator) {
        this(budget, estimator, ignored -> {
        });
    }

    public ContextBudgetAdvisor(ContextBudget budget, ToLongFunction<Prompt> estimator,
            Consumer<ContextBudgetDecision> decisionObserver) {
        this.budget = Objects.requireNonNull(budget, "budget");
        this.estimator = Objects.requireNonNull(estimator, "estimator");
        this.decisionObserver = Objects.requireNonNull(decisionObserver, "decisionObserver");
    }

    public String getName() {
        return getClass().getSimpleName();
    }

    public int getOrder() {
        return DEFAULT_ORDER;
    }

    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        return chain.nextCall(validate(request));
    }

    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        return Flux.defer(() -> {
            return chain.nextStream(validate(request));
        });
    }

    private ChatClientRequest validate(ChatClientRequest request) {
        Prompt prompt = request.prompt();
        var options = prompt.getOptions();
        if (options == null || options.getMaxTokens() == null) {
            throw new IllegalArgumentException("explicit maxTokens required for reserved output");
        }
        if (options.getMaxTokens() < 1 || options.getMaxTokens() > budget.reservedOutputTokens()) {
            throw new IllegalArgumentException("maxTokens exceeds reserved output or is not positive");
        }
        validateToolLoop(prompt);
        long initialTokens = estimate(prompt);
        var removableSections = removableSections(prompt.getInstructions());
        var omittedSectionIds = new ArrayList<String>();
        Prompt finalPrompt = prompt;
        long finalTokens = initialTokens;
        for (var section : removableSections) {
            if (finalTokens <= budget.inputLimit())
                break;
            var remaining = new ArrayList<>(finalPrompt.getInstructions());
            remaining.remove(section);
            finalPrompt = new Prompt(remaining, prompt.getOptions());
            finalTokens = estimate(finalPrompt);
            omittedSectionIds.add(sectionId(section));
        }

        var decision = new ContextBudgetDecision(initialTokens, finalTokens, budget.inputLimit(), omittedSectionIds,
                finalTokens <= budget.inputLimit());
        decisionObserver.accept(decision);
        if (!decision.accepted()) {
            throw new IllegalStateException(
                    "context budget exceeded: estimated=" + finalTokens + ", limit=" + budget.inputLimit());
        }
        return omittedSectionIds.isEmpty() ? request : request.mutate().prompt(finalPrompt).build();
    }

    private long estimate(Prompt prompt) {
        long tokens = estimator.applyAsLong(prompt);
        if (tokens < 0)
            throw new IllegalArgumentException("negative input token estimate");
        return tokens;
    }

    private List<SystemMessage> removableSections(List<Message> instructions) {
        return instructions.stream()
            .filter(SystemMessage.class::isInstance)
            .map(SystemMessage.class::cast)
            .filter(message -> Boolean.TRUE
                .equals(message.getMetadata().get(ContextSectionSource.BUDGET_OMITTABLE_METADATA)))
            .sorted(Comparator.comparingInt(this::sectionPriority))
            .toList();
    }

    private int sectionPriority(SystemMessage message) {
        return (int) message.getMetadata().get(ContextSectionSource.BUDGET_PRIORITY_METADATA);
    }

    private String sectionId(SystemMessage message) {
        return (String) message.getMetadata().get(ContextSectionSource.SECTION_ID_METADATA);
    }

    private void validateToolLoop(Prompt prompt) {
        if (!(prompt.getOptions() instanceof ToolCallingChatOptions options)) {
            return;
        }
        boolean hasTools = !options.getToolCallbacks().isEmpty() || !options.getToolNames().isEmpty();
        if (hasTools && !Boolean.FALSE.equals(options.getInternalToolExecutionEnabled())) {
            throw new IllegalArgumentException(
                    "use ToolCallAdvisor before ContextBudgetAdvisor to check every tool round");
        }
    }

}
