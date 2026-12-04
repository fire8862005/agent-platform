package quick.start.boot.mdsassistant;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.http.HttpHeaders;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.CapabilityDescription;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.ParameterDescription;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor;
import quick.start.boot.agentplatform.core.ScopedBusinessQueryExecutor;
import quick.start.boot.agentplatform.mcp.BusinessCredentials;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * MDS MCP 工具适配边界：仅依赖冻结暴露子集的 {@link ScopedBusinessQueryExecutor} 与只读描述快照，不持有原始目录或 raw
 * handler。
 *
 * 本阶段输出契约为稳定的 JSON 文本投影（字段固定为 {@code capability/source/displayMode/total/rows}），不预建 MCP
 * {@code outputSchema}/{@code structuredContent}，由客户端按 JSON 解析。
 *
 * 严格按以下顺序执行：1) 工具 ID 暴露 scope 校验（zero-oracle）；2) 能力专属 JSON/schema 校验；3)
 * {@link ScopedBusinessQueryExecutor} 独立复核 scope/登记与业务参数；4) 延迟解析 MDS 用户凭据并执行 handler；5)
 * 返回类型化投影结果，所有未知运行时/序列化异常均脱敏为稳定错误码。
 */
final class MdsMcpToolAdapter {

    private static final Logger log = LoggerFactory.getLogger(MdsMcpToolAdapter.class);

    private static final int MAX_INPUT_CHARS = 4096;

    private final ScopedBusinessQueryExecutor<String> executor;

    private final JsonMapper json;

    private final MdsQueryMetrics metrics;

    private final Map<String, CapabilityDescription> descriptionsById;

    private final Map<String, String> inputSchemasById;

    private final Map<String, Map<String, Pattern>> compiledPatternsById;

    MdsMcpToolAdapter(ScopedBusinessQueryExecutor<String> executor, JsonMapper json) {
        this(executor, json, MdsQueryMetrics.NOOP);
    }

    MdsMcpToolAdapter(ScopedBusinessQueryExecutor<String> executor, JsonMapper json, MdsQueryMetrics metrics) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.json = Objects.requireNonNull(json, "json");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        var descriptions = new LinkedHashMap<String, CapabilityDescription>();
        var schemas = new LinkedHashMap<String, String>();
        var patterns = new LinkedHashMap<String, Map<String, Pattern>>();
        for (var capability : executor.descriptions()) {
            Objects.requireNonNull(capability, "capability");
            descriptions.put(capability.id(), capability);
            schemas.put(capability.id(), buildInputSchema(capability));
            var paramPatterns = new LinkedHashMap<String, Pattern>();
            for (var parameter : capability.parameters()) {
                if (parameter.schema().pattern() != null) {
                    paramPatterns.put(parameter.name(), Pattern.compile(parameter.schema().pattern()));
                }
            }
            patterns.put(capability.id(), Map.copyOf(paramPatterns));
        }
        this.descriptionsById = Map.copyOf(descriptions);
        this.inputSchemasById = Map.copyOf(schemas);
        this.compiledPatternsById = Map.copyOf(patterns);
    }

    List<CapabilityDescription> exposedDescriptions() {
        return executor.descriptions();
    }

    String inputSchema(String toolId) {
        return inputSchemasById.get(toolId);
    }

    ToolCallback[] toolCallbacks() {
        return executor.descriptions().stream().map(this::toToolCallback).toArray(ToolCallback[]::new);
    }

    ToolResult callTool(String toolId, String rawJsonArguments, Supplier<BusinessCredentials> credentialSupplier) {
        return executeWithProjection(toolId, rawJsonArguments, credentialSupplier, Function.identity());
    }

    private <T> T executeWithProjection(String toolId, String rawJsonArguments,
            Supplier<BusinessCredentials> credentialSupplier, Function<ToolResult, T> projection) {
        Objects.requireNonNull(credentialSupplier, "credentialSupplier");
        long started = System.nanoTime();
        try {
            var result = executeTool(toolId, rawJsonArguments, credentialSupplier);
            var projected = projection.apply(result);
            recordMetric(toolId, MdsBusinessQuery.Intent.BUSINESS_QUERY, result.source(),
                    MdsQueryAudit.Outcome.SUCCEEDED, started, result.total());
            return projected;
        }
        catch (ToolExecutionException error) {
            recordMetric(toolId, intentForError(error.code()), null, outcomeForError(error.code()), started, null);
            throw error;
        }
    }

    private ToolResult executeTool(String toolId, String rawJsonArguments,
            Supplier<BusinessCredentials> credentialSupplier) {
        // 1. tool ID 暴露 scope 检查优先于任何能力专属参数解析或 JSON Schema 校验（zero-oracle）。
        if (toolId == null || !descriptionsById.containsKey(toolId)) {
            throw new ToolExecutionException("UNSUPPORTED_TOOL", "Unsupported tool");
        }
        var capability = descriptionsById.get(toolId);
        // 2. 能力专属参数解析与协议无关 schema 校验，早于凭据解析。
        var validatedArguments = parseAndValidateArguments(capability, rawJsonArguments);
        // 3. 委托冻结 scope 执行器二次校验 scope、登记与业务参数，全部通过后才延迟解析 MDS 凭据并执行 handler。
        Supplier<String> lazyMdsToken = () -> extractBearerToken(credentialSupplier.get());
        try {
            var result = executor.execute(new BusinessQueryCatalog.Plan(toolId, validatedArguments), lazyMdsToken);
            return ToolResult.from(result);
        }
        catch (ToolExecutionException error) {
            throw error;
        }
        catch (BusinessQueryCatalog.InvalidPlan error) {
            if ("UNKNOWN_CAPABILITY".equals(error.code())) {
                throw new ToolExecutionException("UNSUPPORTED_TOOL", "Unsupported tool");
            }
            throw new ToolExecutionException("INVALID_ARGUMENTS", error.getMessage());
        }
        catch (MdsObjectType.InvalidIdentException error) {
            throw new ToolExecutionException("INVALID_ARGUMENTS", error.getMessage());
        }
        catch (MdsQueries.QueryDenied error) {
            throw new ToolExecutionException("ACCESS_DENIED", "MDS denied access for the authenticated user");
        }
        catch (BusinessQueryPlanExecutor.PlanDeadlineExceededException error) {
            throw new ToolExecutionException("DEADLINE_EXCEEDED", "MDS query exceeded composite deadline");
        }
        catch (RuntimeException error) {
            // 受控诊断日志仅记录工具 ID 与异常类型，严禁输出原始异常消息、凭据或下游响应正文。
            log.warn("MDS MCP tool execution failed tool={} errorType={}", toolId, error.getClass().getSimpleName());
            throw new ToolExecutionException("INTERNAL_ERROR", "MDS tool execution failed");
        }
    }

    String callToolJson(String toolId, String rawJsonArguments, Supplier<BusinessCredentials> credentialSupplier) {
        return executeWithProjection(toolId, rawJsonArguments, credentialSupplier,
                result -> serializeToolResult(toolId, result));
    }

    private String serializeToolResult(String toolId, ToolResult result) {
        try {
            return json.writeValueAsString(result);
        }
        catch (RuntimeException error) {
            log.warn("MDS MCP tool serialization failed tool={} errorType={}", toolId,
                    error.getClass().getSimpleName());
            throw new ToolExecutionException("INTERNAL_ERROR", "MDS tool execution failed");
        }
    }

    private ToolCallback toToolCallback(CapabilityDescription capability) {
        var definition = ToolDefinition.builder()
            .name(capability.id())
            .description(capability.description())
            .inputSchema(inputSchemasById.get(capability.id()))
            .build();
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return definition;
            }

            @Override
            public String call(String toolInput) {
                return call(toolInput, null);
            }

            @Override
            public String call(String toolInput, ToolContext toolContext) {
                try {
                    return callToolJson(capability.id(), toolInput, () -> BusinessCredentials.from(toolContext));
                }
                catch (ToolExecutionException error) {
                    throw new IllegalStateException(formatErrorJson(error));
                }
            }
        };
    }

    private String formatErrorJson(ToolExecutionException error) {
        try {
            return json.writeValueAsString(new ToolError(error.code(), error.getMessage()));
        }
        catch (RuntimeException serializationError) {
            return "{\"code\":\"INTERNAL_ERROR\",\"message\":\"MDS tool execution failed\"}";
        }
    }

    private void recordMetric(String toolId, MdsBusinessQuery.Intent intent, String source,
            MdsQueryAudit.Outcome outcome, long startedNanos, Integer resultCount) {
        try {
            long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
            metrics.record(toolId, intent, source, outcome, durationMs, resultCount);
        }
        catch (RuntimeException error) {
            log.warn("MDS MCP metric recording failed tool={} errorType={}", toolId, error.getClass().getSimpleName());
        }
    }

    private static MdsBusinessQuery.Intent intentForError(String code) {
        return "UNSUPPORTED_TOOL".equals(code) ? null : MdsBusinessQuery.Intent.BUSINESS_QUERY;
    }

    private static MdsQueryAudit.Outcome outcomeForError(String code) {
        return switch (code) {
            case "UNSUPPORTED_TOOL", "INVALID_ARGUMENTS" -> MdsQueryAudit.Outcome.REJECTED;
            case "ACCESS_DENIED", "MISSING_MDS_CREDENTIAL", "EXPIRED_MDS_CREDENTIAL" -> MdsQueryAudit.Outcome.DENIED;
            case "DEADLINE_EXCEEDED" -> MdsQueryAudit.Outcome.TIMED_OUT;
            default -> MdsQueryAudit.Outcome.FAILED;
        };
    }

    private Map<String, String> parseAndValidateArguments(CapabilityDescription capability, String rawJsonArguments) {
        JsonNode root = parseJsonObject(rawJsonArguments);
        var declared = indexParameters(capability);
        rejectUnexpectedParameters(root, declared);
        var patterns = compiledPatternsById.getOrDefault(capability.id(), Map.of());
        var validated = new LinkedHashMap<String, String>();
        for (var parameter : capability.parameters()) {
            String value = extractValidatedParameter(parameter, root.get(parameter.name()),
                    patterns.get(parameter.name()));
            if (value != null) {
                validated.put(parameter.name(), value);
            }
        }
        return Map.copyOf(validated);
    }

    private JsonNode parseJsonObject(String rawJsonArguments) {
        if (rawJsonArguments != null && rawJsonArguments.length() > MAX_INPUT_CHARS) {
            throw new ToolExecutionException("INVALID_ARGUMENTS", "Tool input exceeds maximum length");
        }
        if (rawJsonArguments == null || rawJsonArguments.isBlank()) {
            return json.createObjectNode();
        }
        JsonNode root;
        try {
            root = json.readTree(rawJsonArguments);
        }
        catch (RuntimeException error) {
            throw new ToolExecutionException("INVALID_ARGUMENTS", "Tool input must be valid JSON");
        }
        if (root == null || !root.isObject()) {
            throw new ToolExecutionException("INVALID_ARGUMENTS", "Tool input must be a JSON object");
        }
        return root;
    }

    private static Map<String, ParameterDescription> indexParameters(CapabilityDescription capability) {
        var declared = new LinkedHashMap<String, ParameterDescription>();
        for (var parameter : capability.parameters()) {
            declared.put(parameter.name(), parameter);
        }
        return declared;
    }

    private static void rejectUnexpectedParameters(JsonNode root, Map<String, ParameterDescription> declared) {
        for (var entry : root.properties()) {
            if (!declared.containsKey(entry.getKey())) {
                throw new ToolExecutionException("INVALID_ARGUMENTS", "Unexpected parameter: " + entry.getKey());
            }
        }
    }

    private static String extractValidatedParameter(ParameterDescription parameter, JsonNode valueNode,
            Pattern compiled) {
        if (valueNode == null || valueNode.isNull()) {
            return requireIfMandatory(parameter);
        }
        if (!valueNode.isString()) {
            throw new ToolExecutionException("INVALID_ARGUMENTS", "Parameter must be a string: " + parameter.name());
        }
        String value = valueNode.asString().strip();
        if (value.isEmpty()) {
            return requireIfMandatory(parameter);
        }
        validateStringConstraints(parameter, value, compiled);
        return value;
    }

    private static String requireIfMandatory(ParameterDescription parameter) {
        if (parameter.required()) {
            throw new ToolExecutionException("INVALID_ARGUMENTS", "Missing required parameter: " + parameter.name());
        }
        return null;
    }

    private static void validateStringConstraints(ParameterDescription parameter, String value, Pattern compiled) {
        var schema = parameter.schema();
        if (schema.minLength() != null && value.length() < schema.minLength()) {
            throw new ToolExecutionException("INVALID_ARGUMENTS",
                    "Parameter is shorter than minimum length: " + parameter.name());
        }
        if (schema.maxLength() != null && value.length() > schema.maxLength()) {
            throw new ToolExecutionException("INVALID_ARGUMENTS",
                    "Parameter exceeds maximum length: " + parameter.name());
        }
        if (!schema.allowedValues().isEmpty() && !schema.allowedValues().contains(value)) {
            throw new ToolExecutionException("INVALID_ARGUMENTS",
                    "Parameter value is not allowed: " + parameter.name());
        }
        if (compiled != null && !compiled.matcher(value).matches()) {
            throw new ToolExecutionException("INVALID_ARGUMENTS", "Parameter format is invalid: " + parameter.name());
        }
    }

    private static String extractBearerToken(BusinessCredentials credentials) {
        if (credentials == null) {
            throw new ToolExecutionException("MISSING_MDS_CREDENTIAL", "Authenticated MDS user credential is required");
        }
        var headers = new HttpHeaders();
        try {
            credentials.applyTo(headers);
        }
        catch (IllegalStateException error) {
            throw new ToolExecutionException("EXPIRED_MDS_CREDENTIAL", "Authenticated MDS user credential has expired");
        }
        String authorization = headers.getFirst(HttpHeaders.AUTHORIZATION);
        if (authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String token = authorization.substring(7).strip();
            if (!token.isEmpty()) {
                return token;
            }
        }
        throw new ToolExecutionException("MISSING_MDS_CREDENTIAL",
                "Authenticated MDS Bearer credential header is required");
    }

    private String buildInputSchema(CapabilityDescription capability) {
        var root = new LinkedHashMap<String, Object>();
        root.put("type", "object");
        var properties = new LinkedHashMap<String, Object>();
        var required = new ArrayList<String>();
        for (var parameter : capability.parameters()) {
            var schema = parameter.schema();
            if (!"string".equals(schema.type())) {
                throw new IllegalArgumentException(
                        "Unsupported non-string parameter schema type for MCP tool: " + schema.type());
            }
            var prop = new LinkedHashMap<String, Object>();
            prop.put("type", schema.type());
            prop.put("description", parameter.description());
            if (schema.pattern() != null) {
                prop.put("pattern", schema.pattern());
            }
            if (!schema.allowedValues().isEmpty()) {
                prop.put("enum", schema.allowedValues());
            }
            if (schema.minLength() != null) {
                prop.put("minLength", schema.minLength());
            }
            if (schema.maxLength() != null) {
                prop.put("maxLength", schema.maxLength());
            }
            properties.put(parameter.name(), prop);
            if (parameter.required()) {
                required.add(parameter.name());
            }
        }
        root.put("properties", properties);
        if (!required.isEmpty()) {
            root.put("required", required);
        }
        root.put("additionalProperties", false);
        return json.writeValueAsString(root);
    }

    record ToolResult(String capability, String source, String displayMode, int total, List<?> rows) {

        static ToolResult from(AgentQueryResult<?> result) {
            return new ToolResult(result.capability(), result.source(), result.displayMode(), result.total(),
                    result.rows());
        }

    }

    record ToolError(String code, String message) {

    }

    static final class ToolExecutionException extends RuntimeException {

        private final String code;

        ToolExecutionException(String code, String message) {
            super(message);
            this.code = Objects.requireNonNull(code, "code");
        }

        String code() {
            return code;
        }

    }

}
