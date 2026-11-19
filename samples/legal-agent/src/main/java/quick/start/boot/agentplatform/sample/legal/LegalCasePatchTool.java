package quick.start.boot.agentplatform.sample.legal;

import java.util.Objects;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import org.springframework.ai.tool.ToolCallback;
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
        return TaskStatePatchToolSupport.directTool(NAME,
                "Update only the current case objective; case identity, jurisdiction and facts are read-only.", SCHEMA,
                Patch.class, JSON, patches, new GuardedToolCallback.Limits(MAX_INPUT_CHARS, MAX_OUTPUT_CHARS));
    }

    record Patch(String objective) {
    }

}
