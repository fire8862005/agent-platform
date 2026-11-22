package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.core.EvidenceTrace;
import quick.start.boot.agentplatform.core.AgentExecutionEvent;
import quick.start.boot.agentplatform.core.ExecutionContext;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import quick.start.boot.agentplatform.core.ExecutionEventSink;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.util.UUID;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 一次实际执行的观测状态；不会把业务参数或生成内容写入日志。 */
final class AgentExecution {

    private static final Logger log = LoggerFactory.getLogger(AgentExecution.class);

    private final String id = UUID.randomUUID().toString();

    private final long started = System.nanoTime();

    private final AtomicBoolean ended = new AtomicBoolean();

    private final Observation observation;

    private final ExecutionContext context;

    private final ExecutionEventPublisher events;

    private final AgentExecutionMetrics metrics;

    private final String mode;

    private volatile AgentExecutionMetrics.Usage usage = new AgentExecutionMetrics.Usage("unknown", null, null, null);

    AgentExecution(String mode, ObservationRegistry registry, Observation parent) {
        this(mode, registry, parent, ExecutionMetadata.empty(), ExecutionEventSink.NOOP);
    }

    AgentExecution(String mode, ObservationRegistry registry, Observation parent, ExecutionMetadata metadata,
            ExecutionEventSink sink) {
        this(mode, registry, parent, metadata, sink, null);
    }

    AgentExecution(String mode, ObservationRegistry registry, Observation parent, ExecutionMetadata metadata,
            ExecutionEventSink sink, ExecutionContext parentContext) {
        this(mode, registry, parent, metadata, sink, parentContext, AgentExecutionMetrics.NOOP);
    }

    AgentExecution(String mode, ObservationRegistry registry, Observation parent, ExecutionMetadata metadata,
            ExecutionEventSink sink, ExecutionContext parentContext, AgentExecutionMetrics metrics) {
        context = parentContext == null ? new ExecutionContext(id, metadata) : new ExecutionContext(id, metadata,
                parentContext.rootExecutionId(), parentContext.executionId(), parentContext.depth() + 1);
        this.mode = Objects.requireNonNull(mode, "mode");
        events = new ExecutionEventPublisher(context, sink);
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        observation = Observation.createNotStarted("agent.execution", registry)
            .parentObservation(parent)
            .lowCardinalityKeyValue("mode", mode)
            // 执行 ID 不能作为指标标签，避免无限增长的时间序列。
            .highCardinalityKeyValue("execution.id", id)
            .start();
        log.info("Agent 执行开始：模式={}。", mode);
        log.debug("agent.execution.start executionId={} mode={} rootExecutionId={} parentExecutionId={} depth={}", id,
                mode, context.rootExecutionId(), context.parentExecutionId(), context.depth());
        events.publish((sequence, time) -> new AgentExecutionEvent.Started(context, sequence, time, mode), false);
    }

    ExecutionContext context() {
        return context;
    }

    ExecutionEventPublisher events() {
        return events;
    }

    String id() {
        return id;
    }

    Observation observation() {
        return observation;
    }

    void completed(boolean blocked, EvidenceTrace trace) {
        completed(blocked, trace, trace.toolEvidence().size());
    }

    void completed(boolean blocked, EvidenceTrace trace, int toolCallCount) {
        end(blocked ? "blocked" : "succeeded", trace, null, toolCallCount);
    }

    void failed(Throwable error, EvidenceTrace trace) {
        failed(error, trace, trace.toolEvidence().size());
    }

    void failed(Throwable error, EvidenceTrace trace, int toolCallCount) {
        end(error instanceof java.util.concurrent.CancellationException ? "cancelled"
                : error instanceof TimeoutException ? "timed_out" : "failed", trace, error, toolCallCount);
    }

    void cancelled(EvidenceTrace trace) {
        cancelled(trace, trace.toolEvidence().size());
    }

    void cancelled(EvidenceTrace trace, int toolCallCount) {
        end("cancelled", trace, null, toolCallCount);
    }

    void recordUsage(org.springframework.ai.chat.client.ChatClientResponse response) {
        recordUsage(response == null ? null : response.chatResponse());
    }

    void recordUsage(org.springframework.ai.chat.model.ChatResponse response) {
        if (response == null || response.getMetadata() == null) {
            return;
        }
        var metadata = response.getMetadata();
        var value = metadata.getUsage();
        if (value == null || value instanceof org.springframework.ai.chat.metadata.EmptyUsage) {
            return;
        }
        usage = new AgentExecutionMetrics.Usage(metadata.getModel(), value.getPromptTokens(),
                value.getCompletionTokens(), value.getTotalTokens());
    }

    private void end(String outcome, EvidenceTrace trace, Throwable error, int toolCallCount) {
        if (!ended.compareAndSet(false, true)) {
            return;
        }
        observation.lowCardinalityKeyValue("outcome", outcome);
        observation.lowCardinalityKeyValue("error.type", error == null ? "none" : error.getClass().getName());
        if (error != null) {
            Throwable cause = ExecutionDiagnostics.rootCause(error);
            // 观测后端也只接收异常类型，避免异常消息携带下游响应正文。
            observation.error(new SanitizedExecutionFailure(error.getClass().getName()));
            log.warn("Agent 执行未完成：{}，耗时 {}ms。", failureSummary(outcome, error), elapsedMs());
            log.debug(
                    "agent.execution.end executionId={} outcome={} durationMs={} toolCount={} retrievalSourceCount={} errorType={} causeType={} errorAt={} rootExecutionId={} parentExecutionId={} depth={} diagnostics={}",
                    id, outcome, elapsedMs(), trace.toolEvidence().size(), trace.retrievalSources().size(),
                    error.getClass().getName(), cause.getClass().getName(), ExecutionDiagnostics.location(cause),
                    context.rootExecutionId(), context.parentExecutionId(), context.depth(),
                    ExecutionDiagnostics.describe(error));
        }
        else {
            log.info("Agent 已完成回答：耗时 {}ms，调用工具 {} 次，使用检索来源 {} 个。", elapsedMs(), trace.toolEvidence().size(),
                    trace.retrievalSources().size());
            log.debug(
                    "agent.execution.end executionId={} outcome={} durationMs={} toolCount={} retrievalSourceCount={} rootExecutionId={} parentExecutionId={} depth={}",
                    id, outcome, elapsedMs(), trace.toolEvidence().size(), trace.retrievalSources().size(),
                    context.rootExecutionId(), context.parentExecutionId(), context.depth());
        }
        observation.stop();
        try {
            metrics.record(new AgentExecutionMetrics.Measurement(id, context.metadata(), mode, switch (outcome) {
                case "blocked" -> AgentExecutionMetrics.Outcome.BLOCKED;
                case "cancelled" -> AgentExecutionMetrics.Outcome.CANCELLED;
                case "timed_out" -> AgentExecutionMetrics.Outcome.TIMED_OUT;
                case "failed" -> AgentExecutionMetrics.Outcome.FAILED;
                default -> AgentExecutionMetrics.Outcome.SUCCEEDED;
            }, elapsedMs(), toolCallCount, usage));
        }
        catch (RuntimeException metricsError) {
            log.warn("Agent 执行指标记录失败：{}。", metricsError.getClass().getSimpleName());
        }
        events.publish((sequence, time) -> switch (outcome) {
            case "cancelled" -> new AgentExecutionEvent.Cancelled(context, sequence, time);
            case "failed", "timed_out" -> new AgentExecutionEvent.Failed(context, sequence, time,
                    error.getClass().getName(), outcome.equals("timed_out"));
            default -> new AgentExecutionEvent.Completed(context, sequence, time, outcome.equals("blocked"));
        }, true);
    }

    private long elapsedMs() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    private String failureSummary(String outcome, Throwable error) {
        return switch (outcome) {
            case "cancelled" -> "执行已取消";
            case "timed_out" -> "执行超时";
            default -> "执行失败（" + ExecutionDiagnostics.typeName(error) + "）";
        };
    }

    /** 不保留原始 cause、堆栈或 message，防止观测处理器导出下游敏感正文。 */
    private static final class SanitizedExecutionFailure extends RuntimeException {

        SanitizedExecutionFailure(String errorType) {
            super(errorType, null, false, false);
        }

    }

}
