package quick.start.boot.agentplatform.springai.context;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import reactor.core.publisher.Flux;

/** 显式启用的最终输入检查；放在记忆、RAG 和原生工具循环之后。 */
public final class ContextBudgetAdvisor implements CallAdvisor, StreamAdvisor {

    private static final Logger log = LoggerFactory.getLogger(ContextBudgetAdvisor.class);

    public static final int DEFAULT_ORDER = Integer.MAX_VALUE - 100;

    private final ContextBudget budget;

    private final ToLongFunction<Prompt> estimator;

    private final Consumer<ContextBudgetDecision> decisionObserver;

    private final Optional<ContextOverflowReducer> overflowReducer;

    public ContextBudgetAdvisor(ContextBudget budget, ToLongFunction<Prompt> estimator) {
        this(budget, estimator, ignored -> {
        }, Optional.empty());
    }

    public ContextBudgetAdvisor(ContextBudget budget, ToLongFunction<Prompt> estimator,
            Consumer<ContextBudgetDecision> decisionObserver) {
        this(budget, estimator, decisionObserver, Optional.empty());
    }

    private ContextBudgetAdvisor(ContextBudget budget, ToLongFunction<Prompt> estimator,
            Consumer<ContextBudgetDecision> decisionObserver, Optional<ContextOverflowReducer> overflowReducer) {
        this.budget = Objects.requireNonNull(budget, "budget");
        this.estimator = Objects.requireNonNull(estimator, "estimator");
        this.decisionObserver = Objects.requireNonNull(decisionObserver, "decisionObserver");
        this.overflowReducer = Objects.requireNonNull(overflowReducer, "overflowReducer");
    }

    /** 创建标准文本预算 Advisor，使用默认 JTokkit 文本估算器；不替模型设置 maxTokens。 */
    public static ContextBudgetAdvisor textTokens(int windowTokens, int reservedOutputTokens, int safetyMarginTokens) {
        return textTokens(new ContextBudget(windowTokens, reservedOutputTokens, safetyMarginTokens));
    }

    /** 基于已有 ContextBudget 创建标准文本预算 Advisor，使用默认 JTokkit 文本估算器。 */
    public static ContextBudgetAdvisor textTokens(ContextBudget budget) {
        return new ContextBudgetAdvisor(budget, new TextPromptTokenEstimator(new JTokkitTokenCountEstimator()));
    }

    /** 返回一个启用超限缩减器的 Advisor 副本，保留原有决策观察器；每次预算检查最多调用一次。 */
    public ContextBudgetAdvisor withOverflowReducer(ContextOverflowReducer reducer) {
        return new ContextBudgetAdvisor(budget, estimator, decisionObserver,
                Optional.of(Objects.requireNonNull(reducer, "overflowReducer")));
    }

    /**
     * 返回一个向指定观察器报告预算决策的 Advisor 副本。
     */
    public ContextBudgetAdvisor withDecisionObserver(Consumer<ContextBudgetDecision> observer) {
        return new ContextBudgetAdvisor(budget, estimator, observer, overflowReducer);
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
        String executionId = ContextDiagnostics.executionId(request);
        Prompt prompt = request.prompt();
        validateMaxTokens(executionId, prompt.getOptions());
        long initialTokens = estimate(prompt);
        var removableSections = removableSections(prompt.getInstructions());
        log.debug(
                "agent.context.budget.start executionId={} estimatedInputTokens={} inputLimit={} reservedOutputTokens={} safetyMarginTokens={} removableSections={}",
                executionId, initialTokens, budget.inputLimit(), budget.reservedOutputTokens(),
                budget.safetyMarginTokens(), removableSections.size());
        var omittedSectionIds = new ArrayList<String>();
        Prompt finalPrompt = omitRemovableSections(executionId, prompt, removableSections, initialTokens,
                omittedSectionIds);
        long finalTokens = omittedSectionIds.isEmpty() ? initialTokens : estimate(finalPrompt);
        boolean reducerInvoked = finalTokens > budget.inputLimit() && overflowReducer.isPresent();
        if (reducerInvoked) {
            finalPrompt = reduce(finalPrompt, finalTokens);
            finalTokens = estimate(finalPrompt);
            log.debug("agent.context.budget.reducer executionId={} estimatedInputTokens={} inputLimit={} accepted={}",
                    executionId, finalTokens, budget.inputLimit(), finalTokens <= budget.inputLimit());
        }
        recordDecision(executionId, initialTokens, finalTokens, omittedSectionIds, reducerInvoked);
        return omittedSectionIds.isEmpty() && !reducerInvoked ? request : request.mutate().prompt(finalPrompt).build();
    }

    private void validateMaxTokens(String executionId, org.springframework.ai.chat.prompt.ChatOptions options) {
        if (options == null || options.getMaxTokens() == null) {
            log.debug("agent.context.budget.invalid executionId={} reason=missing_max_tokens", executionId);
            throw new IllegalArgumentException("explicit maxTokens required for reserved output");
        }
        if (options.getMaxTokens() < 1 || options.getMaxTokens() > budget.reservedOutputTokens()) {
            log.debug(
                    "agent.context.budget.invalid executionId={} reason=invalid_max_tokens maxTokens={} reservedOutputTokens={}",
                    executionId, options.getMaxTokens(), budget.reservedOutputTokens());
            throw new IllegalArgumentException("maxTokens exceeds reserved output or is not positive");
        }
    }

    private Prompt omitRemovableSections(String executionId, Prompt prompt, List<SystemMessage> removableSections,
            long initialTokens, List<String> omittedSectionIds) {
        Prompt current = prompt;
        long currentTokens = initialTokens;
        for (var section : removableSections) {
            if (currentTokens <= budget.inputLimit()) {
                break;
            }
            var remaining = new ArrayList<>(current.getInstructions());
            remaining.remove(section);
            current = new Prompt(remaining, prompt.getOptions());
            currentTokens = estimate(current);
            omittedSectionIds.add(sectionId(section));
            log.debug("agent.context.budget.omit executionId={} sectionId={} priority={} estimatedInputTokens={}",
                    executionId, ContextDiagnostics.sectionId(sectionId(section)), sectionPriority(section),
                    currentTokens);
        }
        return current;
    }

    private void recordDecision(String executionId, long initialTokens, long finalTokens,
            List<String> omittedSectionIds, boolean reducerInvoked) {
        var decision = new ContextBudgetDecision(initialTokens, finalTokens, budget.inputLimit(), omittedSectionIds,
                finalTokens <= budget.inputLimit());
        log.debug(
                "agent.context.budget.decision executionId={} accepted={} initialTokens={} finalTokens={} inputLimit={} omittedSections={} reducerInvoked={}",
                executionId, decision.accepted(), initialTokens, finalTokens, budget.inputLimit(),
                omittedSectionIds.size(), reducerInvoked);
        decisionObserver.accept(decision);
        if (!decision.accepted()) {
            throw new IllegalStateException(
                    "context budget exceeded: estimated=" + finalTokens + ", limit=" + budget.inputLimit());
        }
    }

    private Prompt reduce(Prompt prompt, long estimatedInputTokens) {
        List<Message> originalMessages = prompt.getInstructions();
        UserMessage currentRequest = currentUserMessage(originalMessages);
        List<Message> reducedMessages = List.copyOf(Objects.requireNonNull(
                overflowReducer.orElseThrow()
                    .reduce(new ContextOverflowRequest(originalMessages, estimatedInputTokens, budget)),
                "context overflow reducer returned null"));
        if (currentRequest != null && reducedMessages.stream().noneMatch(message -> message == currentRequest)) {
            throw new IllegalArgumentException("context overflow reducer must preserve the current user message");
        }
        return new Prompt(reducedMessages, prompt.getOptions());
    }

    private UserMessage currentUserMessage(List<Message> messages) {
        for (int index = messages.size() - 1; index >= 0; index--) {
            if (messages.get(index) instanceof UserMessage userMessage) {
                return userMessage;
            }
        }
        return null;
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

}
