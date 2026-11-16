package quick.start.boot.agentplatform.springai.context;

import java.util.List;
import java.util.Objects;
import org.springframework.ai.chat.messages.Message;

/**
 * Immutable, already assembled input presented to a reducer only after the context
 * exceeds its budget.
 */
public record ContextOverflowRequest(List<Message> messages, long estimatedInputTokens, ContextBudget budget) {

    public ContextOverflowRequest {
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
        if (estimatedInputTokens < 0) {
            throw new IllegalArgumentException("estimated input tokens must not be negative");
        }
        Objects.requireNonNull(budget, "budget");
        if (estimatedInputTokens <= budget.inputLimit()) {
            throw new IllegalArgumentException("estimated input tokens must exceed the input limit");
        }
    }

}
