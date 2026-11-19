package quick.start.boot.agentplatform.state;

import java.time.Instant;
import java.util.Objects;

/**
 * 只追加的任务事件。载荷属于应用数据，框架不得将其写入日志。
 */
public record TaskRunEvent(long cursor, String eventId, String eventType, String payload, long resultingVersion,
        Instant occurredAt) {

    public TaskRunEvent {
        if (cursor < 1 || resultingVersion < 0)
            throw new IllegalArgumentException("invalid task event cursor or version");
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }

}
