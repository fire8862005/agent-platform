package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.EvidenceTrace;
import quick.start.boot.agentplatform.core.ToolEvidence;
import quick.start.boot.agentplatform.core.AgentExecutionEvent;
import quick.start.boot.agentplatform.core.ExecutionContext;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import quick.start.boot.agentplatform.core.ExecutionEventSink;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

/** 只记录本次请求的回调执行，不定义业务授权或改变 Spring AI 的调用契约。 */
public final class EvidenceToolCallback implements ToolCallback {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(EvidenceToolCallback.class);

    private final String executionId;

    private final ToolCallback delegate;

    private final EvidenceTrace trace;

    private final ObjectMapper json;

    private final ExecutionContext context;

    private final ExecutionEventPublisher events;

    private final Runnable guard;

    private final boolean recordEvidence;

    private final ToolResultPolicy resultPolicy;

    public EvidenceToolCallback(ToolCallback delegate, EvidenceTrace trace, ObjectMapper json, String executionId) {
        this(delegate, trace, json, new ExecutionContext(executionId, ExecutionMetadata.empty()), null);
    }

    EvidenceToolCallback(ToolCallback delegate, EvidenceTrace trace, ObjectMapper json, ExecutionContext context,
            ExecutionEventPublisher events) {
        this(delegate, trace, json, context, events, () -> {
        }, true);
    }

    EvidenceToolCallback(ToolCallback delegate, EvidenceTrace trace, ObjectMapper json, ExecutionContext context,
            ExecutionEventPublisher events, Runnable guard, boolean recordEvidence) {
        this(delegate, trace, json, context, events, guard, recordEvidence, ToolResultPolicy.DEFAULT);
    }

    EvidenceToolCallback(ToolCallback delegate, EvidenceTrace trace, ObjectMapper json, ExecutionContext context,
            ExecutionEventPublisher events, Runnable guard, boolean recordEvidence, ToolResultPolicy resultPolicy) {
        this.delegate = delegate;
        this.trace = trace;
        this.json = json;
        this.executionId = context.executionId();
        this.context = context;
        this.events = events == null ? new ExecutionEventPublisher(context, ExecutionEventSink.NOOP) : events;
        this.guard = guard;
        this.recordEvidence = recordEvidence;
        this.resultPolicy = Objects.requireNonNull(resultPolicy, "resultPolicy");
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    /** 业务观测适配器可读取原工具元数据，执行仍应经过当前装饰器。 */
    public ToolCallback delegate() {
        return delegate;
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    @Override
    public String call(String input) {
        return record(input, () -> delegate.call(input));
    }

    @Override
    public String call(String input, ToolContext context) {
        return record(input, () -> delegate.call(input, context));
    }

    private String record(String input, java.util.function.Supplier<String> invocation) {
        guard.run();
        String toolCallId = java.util.UUID.randomUUID().toString();
        String tool = getToolDefinition().name();
        long started = System.nanoTime();
        log.info("Agent 开始调用工具：{}。", tool);
        log.debug("agent.tool.start executionId={} toolCallId={} tool={}", executionId, toolCallId, tool);
        events.publish(
                (sequence, time) -> new AgentExecutionEvent.ToolStarted(context, sequence, time, toolCallId, tool),
                false);
        var arguments = evidenceArguments(input);
        String result;
        EvidenceRecord.Status status;
        try {
            result = invocation.get();
            status = Objects.requireNonNull(resultPolicy.status(delegate, result), "tool result status");
        }
        catch (RuntimeException | Error error) {
            // 业务异常原样传播给调用方，公开证据不暴露异常中的凭据或下游细节。
            add(toolCallId, tool, arguments, Map.of(ToolEvidence.ERROR_FIELD, "工具执行失败"), EvidenceRecord.Status.FAILED,
                    started, error);
            throw error;
        }
        add(toolCallId, tool, arguments, evidenceResult(result), status, started, null);
        return result;
    }

    private void add(String toolCallId, String tool, Map<String, Object> arguments, Object result,
            EvidenceRecord.Status status, long started, Throwable error) {
        long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        if (recordEvidence)
            trace.add(new ToolEvidence(tool, ToolEvidence.CALLBACK_SOURCE, arguments, result, status, Instant.now(),
                    durationMs));
        events.publish((sequence, time) -> new AgentExecutionEvent.ToolCompleted(context, sequence, time, toolCallId,
                tool, status), false);
        if (error == null) {
            log.info("Agent 已收到工具结果：{} 返回 {}，耗时 {}ms。", tool, status == EvidenceRecord.Status.SUCCEEDED ? "成功" : "未成功",
                    durationMs);
            log.debug("agent.tool.end executionId={} toolCallId={} tool={} status={} durationMs={}", executionId,
                    toolCallId, tool, status, durationMs);
        }
        else {
            Throwable cause = ExecutionDiagnostics.rootCause(error);
            log.warn("Agent 调用工具 {} 失败：{}。", tool, ExecutionDiagnostics.typeName(error));
            log.debug(
                    "agent.tool.end executionId={} toolCallId={} tool={} status={} durationMs={} errorType={} causeType={} diagnostics={}",
                    executionId, toolCallId, tool, status, durationMs, error.getClass().getName(),
                    cause.getClass().getName(), ExecutionDiagnostics.describe(error));
        }
    }

    private Map<String, Object> evidenceArguments(String input) {
        try {
            Map<String, Object> arguments = json.readValue(input, new TypeReference<Map<String, Object>>() {
            });
            return arguments == null ? Map.of() : arguments;
        }
        catch (Exception error) {
            // 解析仅用于记录；参数是否合法由原生回调和业务系统判断。
            return Map.of();
        }
    }

    private Object evidenceResult(String result) {
        if (result == null) {
            return null;
        }
        try {
            return json.readValue(result, Object.class);
        }
        catch (Exception error) {
            return result;
        }
    }

}
