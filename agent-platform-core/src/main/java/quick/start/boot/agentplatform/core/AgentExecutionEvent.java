package quick.start.boot.agentplatform.core;

import java.time.Instant;

/** 与前端协议无关的执行通知；sequence 在单次执行内从 1 递增。 */
public sealed interface AgentExecutionEvent {

    ExecutionContext context();

    long sequence();

    Instant occurredAt();

    record Started(ExecutionContext context, long sequence, Instant occurredAt,
            String mode) implements AgentExecutionEvent {
    }

    /** 仅包含文本入口通过流式回答策略后实际发布的片段。 */
    record Delta(ExecutionContext context, long sequence, Instant occurredAt,
            String text) implements AgentExecutionEvent {
    }

    record ToolStarted(ExecutionContext context, long sequence, Instant occurredAt, String toolCallId,
            String toolName) implements AgentExecutionEvent {
    }

    record ToolCompleted(ExecutionContext context, long sequence, Instant occurredAt, String toolCallId,
            String toolName, EvidenceRecord.Status status) implements AgentExecutionEvent {
    }

    record Completed(ExecutionContext context, long sequence, Instant occurredAt,
            boolean blocked) implements AgentExecutionEvent {
    }

    /** 不携带原始异常、异常消息或堆栈，避免事件被转发时泄漏下游正文。 */
    record Failed(ExecutionContext context, long sequence, Instant occurredAt, String errorType,
            boolean timedOut) implements AgentExecutionEvent {
    }

    record Cancelled(ExecutionContext context, long sequence, Instant occurredAt) implements AgentExecutionEvent {
    }

}
