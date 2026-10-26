package com.example.agentplatform.springai;

import com.example.agentplatform.core.EvidenceTrace;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.util.UUID;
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

    AgentExecution(String mode, ObservationRegistry registry, Observation parent) {
        observation = Observation.createNotStarted("agent.execution", registry)
            .parentObservation(parent)
            .lowCardinalityKeyValue("mode", mode)
            // 执行 ID 不能作为指标标签，避免无限增长的时间序列。
            .highCardinalityKeyValue("execution.id", id)
            .start();
        log.info("agent.execution.start executionId={} mode={}", id, mode);
    }

    String id() {
        return id;
    }

    Observation observation() {
        return observation;
    }

    void completed(AgentChatService.Answer answer, EvidenceTrace trace) {
        end(answer.evidenceStatus() == AnswerEvidenceStatus.BLOCKED ? "blocked" : "succeeded", trace, null);
    }

    void failed(Throwable error, EvidenceTrace trace) {
        end(error instanceof TimeoutException ? "timed_out" : "failed", trace, error);
    }

    void cancelled(EvidenceTrace trace) {
        end("cancelled", trace, null);
    }

    private void end(String outcome, EvidenceTrace trace, Throwable error) {
        if (!ended.compareAndSet(false, true)) {
            return;
        }
        observation.lowCardinalityKeyValue("outcome", outcome);
        if (error != null) {
            Throwable cause = org.springframework.core.NestedExceptionUtils.getMostSpecificCause(error);
            // 观测后端也只接收异常类型，避免异常消息携带下游响应正文。
            observation.lowCardinalityKeyValue("error.type", error.getClass().getName());
            log.warn(
                    "agent.execution.end executionId={} outcome={} durationMs={} toolCount={} errorType={} causeType={} errorAt={}",
                    id, outcome, elapsedMs(), trace.snapshot().size(), error.getClass().getName(),
                    cause.getClass().getName(),
                    cause.getStackTrace().length == 0 ? "unknown" : cause.getStackTrace()[0]);
        }
        else {
            log.info("agent.execution.end executionId={} outcome={} durationMs={} toolCount={}", id, outcome,
                    elapsedMs(), trace.snapshot().size());
        }
        observation.stop();
    }

    private long elapsedMs() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

}
