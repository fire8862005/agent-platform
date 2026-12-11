package quick.start.boot.agentplatform.state;

import java.util.Objects;

/** 一次任务状态迁移中追加的有序领域事件。 */
public record TaskRunEventData(String eventId, String eventType, String payload) {

    public TaskRunEventData {
        if (eventId == null || eventId.isBlank() || eventId.length() > 128)
            throw new IllegalArgumentException("eventId must contain 1..128 characters");
        if (eventType == null || !eventType.matches("[A-Z][A-Z0-9_]{0,63}"))
            throw new IllegalArgumentException("eventType must be an uppercase identifier of at most 64 characters");
        Objects.requireNonNull(payload, "payload");
        if (payload.length() > 65_536)
            throw new IllegalArgumentException("event payload exceeds 65536 characters");
    }

}
