package quick.start.boot.agentplatform.state;

import java.util.Objects;

/**
 * One compare-and-set lifecycle update and its idempotent event identity. Event types use
 * uppercase identifiers.
 */
public record TaskRunCommand<S>(long expectedVersion, TaskRunStatus status, S state,
        TaskRunInteraction pendingInteraction, String eventId, String eventType, String eventPayload) {

    public TaskRunCommand {
        if (expectedVersion < 0 || expectedVersion == Long.MAX_VALUE)
            throw new IllegalArgumentException("expectedVersion must be in [0, Long.MAX_VALUE)");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(state, "state");
        TaskRunSnapshot.requirePendingInteraction(status, pendingInteraction);
        requireToken(eventId, "eventId", 128);
        if (eventType == null || !eventType.matches("[A-Z][A-Z0-9_]{0,63}"))
            throw new IllegalArgumentException("eventType must be an uppercase identifier of at most 64 characters");
        Objects.requireNonNull(eventPayload, "eventPayload");
        if (eventPayload.length() > 65_536)
            throw new IllegalArgumentException("eventPayload exceeds 65536 characters");
    }

    private static void requireToken(String value, String name, int maximum) {
        if (value == null || value.isBlank() || value.length() > maximum)
            throw new IllegalArgumentException(name + " must contain 1.." + maximum + " characters");
    }

}
