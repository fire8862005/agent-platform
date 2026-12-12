package quick.start.boot.agentplatform.state;

import java.util.function.Function;
import java.util.function.UnaryOperator;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import quick.start.boot.agentplatform.springai.tool.GuardedToolCallback;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 只接受空对象；授权、确认和 CAS 仍由绑定的业务操作执行。 */
public final class TaskOperationTool {

    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();

    private TaskOperationTool() {
    }

    @FunctionalInterface
    public interface Operation<S> {

        TaskSnapshot<S> execute(TaskKey owner, long version);

    }

    public static <S> ToolCallback create(String name, String description, TaskAgentSupport<S> tasks,
            Operation<S> operation, Function<TaskSnapshot<S>, ?> projection, int maxOutputChars) {
        var definition = ToolDefinition.builder()
            .name(name)
            .description(description)
            .inputSchema("{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}")
            .build();
        var tool = new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return definition;
            }

            public String call(String input) {
                throw new IllegalArgumentException("task context required");
            }

            public String call(String input, ToolContext context) {
                var result = operation.execute(tasks.owner(context), tasks.observedVersion(context));
                return JSON.writeValueAsString(projection.apply(result));
            }
        };
        return new GuardedToolCallback(tool,
                new GuardedToolCallback.Policy(new GuardedToolCallback.Limits(128, maxOutputChars),
                        TaskOperationTool::authorize, UnaryOperator.identity()));
    }

    private static void authorize(String input, ToolContext context) {
        try {
            var args = JSON.readTree(input);
            if (!args.isObject() || !args.isEmpty())
                throw new IllegalArgumentException("expected {}");
        }
        catch (JacksonException invalid) {
            throw new IllegalArgumentException("invalid tool JSON", invalid);
        }
    }

}
