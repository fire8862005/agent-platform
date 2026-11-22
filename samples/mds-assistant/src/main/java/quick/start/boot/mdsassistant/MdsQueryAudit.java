package quick.start.boot.mdsassistant;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

record MdsQueryAudit(String requestId, String actor, Instant occurredAt, String intent, String capability,
        Outcome outcome, String source, Integer resultCount, long durationMs, String errorCode) {

    enum Outcome {

        SUCCEEDED, REJECTED, DENIED, FAILED, TIMED_OUT

    }

    MdsQueryAudit {
        UUID.fromString(Objects.requireNonNull(requestId, "requestId"));
        if (actor != null && (actor.isBlank() || actor.length() > 64)) {
            throw new IllegalArgumentException("actor must contain 1..64 characters");
        }
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(outcome, "outcome");
        if (intent != null && intent.length() > 32) {
            throw new IllegalArgumentException("intent is too long");
        }
        if (capability != null && capability.length() > 128) {
            throw new IllegalArgumentException("capability is too long");
        }
        if (source != null && source.length() > 512) {
            throw new IllegalArgumentException("source is too long");
        }
        if (resultCount != null && resultCount < 0) {
            throw new IllegalArgumentException("resultCount must not be negative");
        }
        if (durationMs < 0) {
            throw new IllegalArgumentException("durationMs must not be negative");
        }
        if (errorCode != null && errorCode.length() > 64) {
            throw new IllegalArgumentException("errorCode is too long");
        }
    }

}
