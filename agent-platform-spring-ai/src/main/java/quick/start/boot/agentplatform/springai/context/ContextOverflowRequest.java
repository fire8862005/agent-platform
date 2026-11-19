package quick.start.boot.agentplatform.springai.context;

import java.util.List;
import java.util.Objects;
import org.springframework.ai.chat.messages.Message;

/**
 * 上下文超出预算时传给裁剪器的已组装输入；此输入不可变。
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
