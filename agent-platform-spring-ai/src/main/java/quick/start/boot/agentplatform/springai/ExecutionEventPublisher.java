package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.core.AgentExecutionEvent;
import quick.start.boot.agentplatform.core.ExecutionContext;
import quick.start.boot.agentplatform.core.ExecutionEventSink;
import java.time.Instant;
import java.util.function.BiFunction;

/** 每次执行独占的事件出口；终态之后丢弃迟到的模型和工具通知。 */
final class ExecutionEventPublisher {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ExecutionEventPublisher.class);

    private final ExecutionContext context;

    private final ExecutionEventSink sink;

    private long sequence;

    private boolean ended;

    ExecutionEventPublisher(ExecutionContext context, ExecutionEventSink sink) {
        this.context = context;
        this.sink = sink;
    }

    synchronized void publish(BiFunction<Long, Instant, AgentExecutionEvent> event, boolean terminal) {
        if (ended) {
            return;
        }
        ended = terminal;
        var notification = event.apply(++sequence, Instant.now());
        try {
            sink.accept(notification);
        }
        catch (RuntimeException | Error failure) {
            log.warn("Agent 事件通知失败：事件类型={}，错误类型={}。", notification.getClass().getSimpleName(),
                    ExecutionDiagnostics.typeName(failure));
            log.debug("agent.event.failed executionId={} sequence={} eventType={} errorType={}", context.executionId(),
                    sequence, notification.getClass().getSimpleName(), failure.getClass().getName());
        }
    }

}
