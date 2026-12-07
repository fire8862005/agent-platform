package quick.start.boot.agentplatform.state;

import java.util.Map;
import java.util.Objects;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import quick.start.boot.agentplatform.springai.tool.GuardedToolCallback;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

/**
 * 为任务状态补丁工具提供共用的严格校验与执行支持。
 */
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

    public static <S, P> ToolCallback directTool(String name, String description, String inputSchema,
            Class<P> patchType, ObjectMapper json, TaskStatePatchAccess<S, P> patches,
            GuardedToolCallback.Limits limits) {
        requireDefinition(name, description, inputSchema);
        Objects.requireNonNull(patchType, "patchType");
        Objects.requireNonNull(json, "json");
        Objects.requireNonNull(patches, "patches");
        Objects.requireNonNull(limits, "limits");
        var reader = strictReader(json.readerFor(patchType));
        ToolCallback delegate = new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return definition(name, description, inputSchema);
            }

            public String call(String input) {
                throw new IllegalArgumentException("task context required");
            }

            public String call(String input, ToolContext context) {
                var observed = patches.observed(context);
                P patch;
                try {
                    patch = reader.readValue(input);
                }
                catch (JacksonException invalidModelInput) {
                    return encode(json, new TaskStatePatchResult.Rejected<>(observed,
                            "invalid patch JSON; task state was not changed"));
                }
                if (patch == null)
                    return encode(json, new TaskStatePatchResult.Rejected<>(observed,
                            "patch input must not be null; task state was not changed"));
                return encode(json, patches.apply(context, patch));
            }
        };
        return guarded(delegate, limits);
    }

    public static <S, P> ToolCallback proposalTool(String name, String description,
            TaskStatePatchProposalValidator<P> validator, ObjectMapper json, TaskAgentSupport<S> support,
            TaskStatePatchAccess<S, P> patches, GuardedToolCallback.Limits limits) {
        Objects.requireNonNull(validator, "validator");
        Objects.requireNonNull(support, "support");
        Objects.requireNonNull(patches, "patches");
        Objects.requireNonNull(json, "json");
        Objects.requireNonNull(limits, "limits");
        requireDefinition(name, description, "{}");
        String inputSchema = validator.jsonSchema(json);
        var proposalType = new TypeReference<Map<String, TaskStatePatchProposal.Field>>() {
        };
        var reader = strictReader(json.readerFor(proposalType));
        ToolCallback delegate = new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return definition(name, description, inputSchema);
            }

            public String call(String input) {
                throw new IllegalArgumentException("task context required");
            }

            public String call(String input, ToolContext context) {
                var observed = patches.observed(context);
                String userMessage = support.observedUserMessage(context);
                TaskStatePatchProposal proposal;
                try {
                    Map<String, TaskStatePatchProposal.Field> fields = reader.readValue(input);
                    if (fields == null)
                        return encodeRejected(json, observed,
                                TaskStatePatchProposalValidator.RejectionCode.INVALID_PROPOSAL,
                                "invalid proposal JSON; task state was not changed");
                    proposal = new TaskStatePatchProposal(fields);
                }
                catch (JacksonException invalidModelInput) {
                    return encodeRejected(json, observed,
                            TaskStatePatchProposalValidator.RejectionCode.INVALID_PROPOSAL,
                            "invalid proposal JSON; task state was not changed");
                }
                var validation = validator.validate(proposal, userMessage);
                if (validation.rejectionReason() != null)
                    return encodeRejected(json, observed, validation.rejectionCode(), validation.rejectionReason());
                if (!validation.clarificationQuestions().isEmpty())
                    return encode(json, new TaskStatePatchResult.ClarificationRequired<>(observed,
                            validation.clarificationQuestions()));
                return encode(json, patches.apply(context, validation.patch()));
            }
        };
        return guarded(delegate, limits);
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

    private static ToolDefinition definition(String name, String description, String inputSchema) {
        return ToolDefinition.builder().name(name).description(description).inputSchema(inputSchema).build();
    }

    private static void requireDefinition(String name, String description, String inputSchema) {
        if (name == null || name.isBlank() || description == null || description.isBlank() || inputSchema == null
                || inputSchema.isBlank())
            throw new IllegalArgumentException("tool name, description and schema must not be blank");
    }

    private static ObjectReader strictReader(ObjectReader reader) {
        return reader.with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    private static String encodeRejected(ObjectMapper json, TaskSnapshot<?> observed,
            TaskStatePatchProposalValidator.RejectionCode code, String reason) {
        return encode(json,
                Map.of("status", REJECTED, "version", observed.version(), "code", code.name(), "reason", reason));
    }

    private static String encode(ObjectMapper json, TaskStatePatchResult<?> result) {
        return encode(json, toToolResult(result));
    }

    private static String encode(ObjectMapper json, Map<String, Object> result) {
        try {
            return json.writeValueAsString(result);
        }
        catch (JacksonException serializationFailure) {
            throw new IllegalStateException("cannot encode task state patch result", serializationFailure);
        }
    }

    private static ToolCallback guarded(ToolCallback tool, GuardedToolCallback.Limits limits) {
        return new GuardedToolCallback(tool,
                new GuardedToolCallback.Policy(limits, TaskStatePatchToolSupport::authorize, value -> value));
    }

}
