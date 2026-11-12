package quick.start.boot.agentplatform.sample.booking;

import java.util.Objects;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import quick.start.boot.agentplatform.sample.booking.BookingTask.ConstraintPatch;
import quick.start.boot.agentplatform.state.TaskAgentSupport;
import quick.start.boot.agentplatform.state.TaskStatePatchAccess;
import quick.start.boot.agentplatform.state.TaskStatePatchToolSupport;
import quick.start.boot.agentplatform.springai.tool.GuardedToolCallback;

/** 只允许模型提出订票约束补丁；服务端绑定 owner、版本与领域 reviewer。 */
public final class BookingPatchTool {

    public static final String NAME = "amend_booking_constraints";

    private static final int MAX_INPUT_CHARS = 1024;

    private static final int MAX_OUTPUT_CHARS = 2048;

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private static final String SCHEMA = """
            {"type":"object","properties":{"date":{"type":"string","format":"date"},"origin":{"type":"string"},"destination":{"type":"string"},"maxTotalCny":{"type":"number"}},"additionalProperties":false}
            """;

    private BookingPatchTool() {
    }

    public static ToolCallback create(BookingService service, TaskAgentSupport<BookingTask> support) {
        Objects.requireNonNull(service, "service");
        TaskStatePatchAccess<BookingTask, ConstraintPatch> patches = support.statePatches(BookingTask.class,
                service.amendmentReviewer());
        ToolCallback tool = new ToolCallback() {

            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder()
                    .name(NAME)
                    .description("提出订票约束变更；信息不足、字段冲突或违反业务规则时返回结构化结果，不会提交订单")
                    .inputSchema(SCHEMA)
                    .build();
            }

            public String call(String input) {
                throw new IllegalArgumentException("task context required");
            }

            public String call(String input, ToolContext context) {
                try {
                    var changes = JSON.readValue(input, ConstraintPatch.class);
                    return JSON
                        .writeValueAsString(TaskStatePatchToolSupport.toToolResult(patches.apply(context, changes)));
                }
                catch (JsonProcessingException invalid) {
                    throw new IllegalArgumentException("invalid booking constraint patch", invalid);
                }
            }

        };
        return new GuardedToolCallback(tool,
                new GuardedToolCallback.Policy(new GuardedToolCallback.Limits(MAX_INPUT_CHARS, MAX_OUTPUT_CHARS),
                        TaskStatePatchToolSupport::authorize, java.util.function.UnaryOperator.identity()));
    }

}
