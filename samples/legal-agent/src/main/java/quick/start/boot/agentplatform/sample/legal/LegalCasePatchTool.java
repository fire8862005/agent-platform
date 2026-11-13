package quick.start.boot.agentplatform.sample.legal;

import java.util.Objects;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import quick.start.boot.agentplatform.state.TaskStatePatchAccess;
import quick.start.boot.agentplatform.state.TaskStatePatchToolSupport;
import quick.start.boot.agentplatform.springai.tool.GuardedToolCallback;

/** 仅变更案件工作目标；案件身份与管辖地不接受模型写入。 */
final class LegalCasePatchTool {

    static final String NAME = "update_case_objective";

    private static final int MAX_INPUT_CHARS = 1024;

    private static final int MAX_OUTPUT_CHARS = 2048;

    private static final ObjectMapper JSON = tools.jackson.databind.json.JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build();

    private static final String SCHEMA = """
            {"type":"object","properties":{"objective":{"type":"string"}},"additionalProperties":false}
            """;

    private LegalCasePatchTool() {
    }

    static ToolCallback create(TaskStatePatchAccess<LegalCaseAgent.CaseContext, Patch> patches) {
        Objects.requireNonNull(patches, "patches");
        ToolCallback tool = new ToolCallback() {

            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder()
                    .name(NAME)
                    .description("更新当前案件的工作目标；案件编号、管辖地和案件事实不可由此工具修改")
                    .inputSchema(SCHEMA)
                    .build();
            }

            public String call(String input) {
                throw new IllegalArgumentException("task context required");
            }

            public String call(String input, ToolContext context) {
                try {
                    var patch = JSON.readValue(input, Patch.class);
                    var result = patches.apply(context, patch);
                    return JSON.writeValueAsString(TaskStatePatchToolSupport.toToolResult(result));
                }
                catch (JacksonException invalid) {
                    throw new IllegalArgumentException("invalid case objective patch", invalid);
                }
            }

        };
        return new GuardedToolCallback(tool,
                new GuardedToolCallback.Policy(new GuardedToolCallback.Limits(MAX_INPUT_CHARS, MAX_OUTPUT_CHARS),
                        TaskStatePatchToolSupport::authorize, java.util.function.UnaryOperator.identity()));
    }

    record Patch(String objective) {
    }

}
