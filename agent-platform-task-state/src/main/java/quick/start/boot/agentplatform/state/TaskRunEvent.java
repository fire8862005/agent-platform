package quick.start.boot.agentplatform.state;

import java.time.Instant;
import java.util.Objects;

/**
 * Append-only task event. Payload is application data and must not be logged by the
 * framework.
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
