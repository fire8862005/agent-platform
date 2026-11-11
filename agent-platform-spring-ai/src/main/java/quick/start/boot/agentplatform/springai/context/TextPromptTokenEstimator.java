package quick.start.boot.agentplatform.springai.context;

import java.util.Objects;
import java.util.function.ToLongFunction;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.MediaContent;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tokenizer.TokenCountEstimator;

/** 文本近似估算；协议开销由安全余量补足，多模态须提供模型专用估算器。 */
public final class TextPromptTokenEstimator implements ToLongFunction<Prompt> {

    private static final int MESSAGE_OVERHEAD = 4;

    private static final int REPLY_OVERHEAD = 3;

    private final TokenCountEstimator tokenizer;

    public TextPromptTokenEstimator(TokenCountEstimator tokenizer) {
        this.tokenizer = Objects.requireNonNull(tokenizer, "tokenizer");
    }

    public long applyAsLong(Prompt prompt) {
        long total = REPLY_OVERHEAD;
        for (Message message : prompt.getInstructions()) {
            total = Math.addExact(total, messageTokens(message));
        }
        return Math.addExact(total, toolTokens(prompt));
    }

    private long messageTokens(Message message) {
        if (message instanceof MediaContent media && !media.getMedia().isEmpty()) {
            throw new IllegalArgumentException("multimodal prompt requires a model-specific estimator");
        }
        long total = MESSAGE_OVERHEAD + textTokens(message.getText());
        if (message instanceof AssistantMessage assistant) {
            for (var call : assistant.getToolCalls()) {
                total = Math.addExact(total, textTokens(call.id()) + textTokens(call.type()) + textTokens(call.name())
                        + textTokens(call.arguments()));
            }
        }
        if (message instanceof ToolResponseMessage tool) {
            for (var response : tool.getResponses()) {
                total = Math.addExact(total,
                        textTokens(response.id()) + textTokens(response.name()) + textTokens(response.responseData()));
            }
        }
        return total;
    }

    private long toolTokens(Prompt prompt) {
        if (!(prompt.getOptions() instanceof ToolCallingChatOptions options)) {
            return 0;
        }
        if (!options.getToolNames().isEmpty()) {
            throw new IllegalArgumentException("resolve toolNames to toolCallbacks before estimating tool schemas");
        }
        long total = 0;
        for (var callback : options.getToolCallbacks()) {
            var definition = callback.getToolDefinition();
            total = Math.addExact(total, textTokens(definition.name()) + textTokens(definition.description())
                    + textTokens(definition.inputSchema()));
        }
        return total;
    }

    private long textTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int tokens = tokenizer.estimate(text);
        if (tokens < 0) {
            throw new IllegalArgumentException("negative tokenizer estimate");
        }
        return tokens;
    }

}
