package quick.start.boot.agentplatform.state;

import java.util.Map;
import java.util.Objects;
import org.springframework.ai.chat.model.ToolContext;

/** 提供任务状态补丁工具共用的输入边界与结构化结果协议。 */
public final class TaskStatePatchToolSupport {

    private static final String APPLIED = "applied";

    private static final String CLARIFICATION_REQUIRED = "clarification_required";

    private static final String CONFLICT = "conflict";

    private static final String REJECTED = "rejected";

    private TaskStatePatchToolSupport() {
    }

    public static void authorize(String input, ToolContext context) {
        if (context == null)
            throw new IllegalArgumentException("task context required");
        if (input == null || input.isBlank())
            throw new IllegalArgumentException("tool input is required");
    }

    public static Map<String, Object> toToolResult(TaskStatePatchResult<?> result) {
        Objects.requireNonNull(result, "result");
        if (result instanceof TaskStatePatchResult.Applied<?> applied)
            return Map.of("status", APPLIED, "version", applied.snapshot().version(), "rebaseReason",
                    applied.rebaseReason().orElse(""));
        if (result instanceof TaskStatePatchResult.ClarificationRequired<?> clarification)
            return Map.of("status", CLARIFICATION_REQUIRED, "questions", clarification.questions());
        if (result instanceof TaskStatePatchResult.Conflict<?> conflict)
            return Map.of("status", CONFLICT, "version", conflict.current().version(), "fields", conflict.fields(),
                    "reason", conflict.reason());
        var rejected = (TaskStatePatchResult.Rejected<?>) result;
        return Map.of("status", REJECTED, "version", rejected.current().version(), "reason", rejected.reason());
    }

}
