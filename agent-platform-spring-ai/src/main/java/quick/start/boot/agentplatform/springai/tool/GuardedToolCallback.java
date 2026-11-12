package quick.start.boot.agentplatform.springai.tool;

import java.util.function.BiConsumer;
import java.util.function.UnaryOperator;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import java.util.Map;
import java.util.Objects;

/** 显式业务工具边界；返回大小检查无法撤回已经发生的外部操作。 */
public final class GuardedToolCallback implements ToolCallback {

    private final ToolCallback delegate;

    private final Policy policy;

    public GuardedToolCallback(ToolCallback delegate, Policy policy) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    public String call(String input) {
        return call(input, new ToolContext(Map.of()));
    }

    public String call(String input, ToolContext context) {
        if (input == null || input.length() > policy.limits().maxInputChars())
            throw new IllegalArgumentException("tool input is null or exceeds size limit");
        policy.authorize().accept(input, Objects.requireNonNull(context, "context"));
        String raw = delegate.call(input, context);
        checkOutput(raw);
        String projected = policy.projection().apply(raw);
        checkOutput(projected);
        return projected;
    }

    private void checkOutput(String output) {
        if (output == null || output.length() > policy.limits().maxOutputChars())
            throw new IllegalStateException(
                    "tool output is null or exceeds size limit; side effects may already have occurred");
    }

    public record Limits(int maxInputChars, int maxOutputChars) {
        public Limits {
            if (maxInputChars < 1 || maxOutputChars < 1)
                throw new IllegalArgumentException("tool size limits must be positive");
        }
    }

    public record Policy(Limits limits, BiConsumer<String, ToolContext> authorize, UnaryOperator<String> projection) {
        public Policy {
            Objects.requireNonNull(limits, "limits");
            Objects.requireNonNull(authorize, "authorize");
            Objects.requireNonNull(projection, "projection");
        }
    }

}
