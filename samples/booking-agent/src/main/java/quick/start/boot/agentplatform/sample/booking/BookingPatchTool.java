package quick.start.boot.agentplatform.sample.booking;

import java.util.Objects;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import quick.start.boot.agentplatform.sample.booking.BookingTask.ConstraintPatch;
import quick.start.boot.agentplatform.state.TaskAgentSupport;
import quick.start.boot.agentplatform.state.TaskStatePatchAccess;
import quick.start.boot.agentplatform.state.TaskStatePatchProposal;
import quick.start.boot.agentplatform.state.TaskStatePatchResult;
import quick.start.boot.agentplatform.state.TaskStatePatchToolSupport;
import quick.start.boot.agentplatform.springai.tool.GuardedToolCallback;

/** 只允许模型提出订票约束补丁；服务端绑定 owner、版本与领域 reviewer。 */
public final class BookingPatchTool {

    public static final String NAME = "amend_booking_constraints";

    public static final String USER_MESSAGE_CONTEXT_KEY = BookingPatchTool.class.getName() + ".userMessage";

    private static final int MAX_INPUT_CHARS = 1024;

    private static final int MAX_OUTPUT_CHARS = 2048;

    private static final ObjectMapper JSON = tools.jackson.databind.json.JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build();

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
                    .description(
                            "依据用户本轮原话提出订票约束字段变更。只提交 schema 中注册且用户明确提到的字段；每项提供原文 evidence。status=PROVIDED 时 value 必须明确，MISSING 或 AMBIGUOUS 表示必须澄清，未提及字段省略。每个字段的格式遵从该字段的 description；日期 value 必须逐字摘录用户原话，不能自行心算或换算。缺失、歧义、无效或无原文依据时不会修改任务。只有返回 applied 才表示约束已更新")
                    .inputSchema(service.proposalSchema(JSON))
                    .build();
            }

            public String call(String input) {
                throw new IllegalArgumentException("task context required");
            }

            public String call(String input, ToolContext context) {
                try {
                    var observed = support.observedSnapshot(context, BookingTask.class);
                    TaskStatePatchProposal proposal;
                    try {
                        var fields = JSON.readValue(input,
                                new TypeReference<java.util.Map<String, TaskStatePatchProposal.Field>>() {
                                });
                        proposal = new TaskStatePatchProposal(fields);
                    }
                    catch (JacksonException invalidProposal) {
                        return JSON.writeValueAsString(
                                TaskStatePatchToolSupport.toToolResult(new TaskStatePatchResult.Rejected<>(observed,
                                        "模型提议格式无效，未修改任务。请使用 PROVIDED、MISSING、AMBIGUOUS 或 UNCHANGED 状态。")));
                    }
                    var userMessage = context == null ? null : context.getContext().get(USER_MESSAGE_CONTEXT_KEY);
                    if (!(userMessage instanceof String message))
                        throw new IllegalArgumentException("trusted user message is required");
                    var validation = service.validateProposal(proposal, message);
                    if (validation.rejectionReason() != null)
                        return JSON.writeValueAsString(TaskStatePatchToolSupport
                            .toToolResult(new TaskStatePatchResult.Rejected<>(observed, validation.rejectionReason())));
                    if (!validation.clarificationQuestions().isEmpty())
                        return JSON.writeValueAsString(
                                TaskStatePatchToolSupport.toToolResult(new TaskStatePatchResult.ClarificationRequired<>(
                                        observed, validation.clarificationQuestions())));
                    var result = patches.apply(context, validation.patch());
                    return JSON.writeValueAsString(TaskStatePatchToolSupport.toToolResult(result));
                }
                catch (JacksonException invalid) {
                    throw new IllegalArgumentException("invalid booking constraint patch", invalid);
                }
            }

        };
        return new GuardedToolCallback(tool,
                new GuardedToolCallback.Policy(new GuardedToolCallback.Limits(MAX_INPUT_CHARS, MAX_OUTPUT_CHARS),
                        TaskStatePatchToolSupport::authorize, java.util.function.UnaryOperator.identity()));
    }

}
