package quick.start.boot.agentplatform.state;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/**
 * 一次比较并更新的生命周期命令及其幂等事件标识。事件类型使用大写标识符。
 */
public record TaskRunCommand<S>(long expectedVersion, TaskRunStatus status, S state,
        TaskRunInteraction pendingInteraction, List<TaskRunEventData> events, String leaseToken) {

    public TaskRunCommand {
        if (expectedVersion < 0 || expectedVersion == Long.MAX_VALUE)
            throw new IllegalArgumentException("expectedVersion must be in [0, Long.MAX_VALUE)");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(state, "state");
        if (leaseToken != null && (leaseToken.isBlank() || leaseToken.length() > 128))
            throw new IllegalArgumentException("invalid lease token");
        TaskRunSnapshot.requirePendingInteraction(status, pendingInteraction);
        events = List.copyOf(Objects.requireNonNull(events, "events"));
        if (events.isEmpty())
            throw new IllegalArgumentException("at least one task event is required");
        var eventIds = new HashSet<String>();
        for (var event : events) {
            Objects.requireNonNull(event, "event");
            if (!eventIds.add(event.eventId()))
                throw new IllegalArgumentException("duplicate eventId in task command");
        }
    }

}
