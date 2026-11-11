package quick.start.boot.agentplatform.springai.context;

import java.util.Objects;
import java.util.function.ToLongFunction;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import reactor.core.publisher.Flux;

/** 显式启用的最终输入检查；放在记忆、RAG 和原生工具循环之后。 */
public final class ContextBudgetAdvisor implements CallAdvisor, StreamAdvisor {

    public static final int DEFAULT_ORDER = Integer.MAX_VALUE - 100;

    private final ContextBudget budget;

    private final ToLongFunction<Prompt> estimator;

    public ContextBudgetAdvisor(ContextBudget budget, ToLongFunction<Prompt> estimator) {
        this.budget = Objects.requireNonNull(budget, "budget");
        this.estimator = Objects.requireNonNull(estimator, "estimator");
    }

    public String getName() {
        return getClass().getSimpleName();
    }

    public int getOrder() {
        return DEFAULT_ORDER;
    }

    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        validate(request.prompt());
        return chain.nextCall(request);
    }

    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        return Flux.defer(() -> {
            validate(request.prompt());
            return chain.nextStream(request);
        });
    }

    private void validate(Prompt prompt) {
        var options = prompt.getOptions();
        if (options == null || options.getMaxTokens() == null) {
            throw new IllegalArgumentException("explicit maxTokens required for reserved output");
        }
        if (options.getMaxTokens() < 1 || options.getMaxTokens() > budget.reservedOutputTokens()) {
            throw new IllegalArgumentException("maxTokens exceeds reserved output or is not positive");
        }
        validateToolLoop(prompt);
        long tokens = estimator.applyAsLong(prompt);
        if (tokens < 0) {
            throw new IllegalArgumentException("negative input token estimate");
        }
        if (tokens > budget.inputLimit()) {
            throw new IllegalStateException(
                    "context budget exceeded: estimated=" + tokens + ", limit=" + budget.inputLimit());
        }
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
