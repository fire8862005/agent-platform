package quick.start.boot.agentplatform.web;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.springframework.http.codec.ServerSentEvent;
import quick.start.boot.agentplatform.state.TaskRunEvent;
import reactor.core.publisher.Flux;

/**
 * Generic HTTP adapter for replaying durable task events without exposing event payloads.
 */
public final class TaskRunSseSupport {

    private TaskRunSseSupport() {
    }

    public static long parseCursor(String lastEventId, Long after) {
        if (lastEventId != null && !lastEventId.isBlank()) {
            try {
                long parsed = Long.parseLong(lastEventId);
                if (parsed >= 0)
                    return parsed;
            }
            catch (NumberFormatException ignored) {
                // Invalid reconnect cursors are rejected below.
            }
            throw new IllegalArgumentException("Last-Event-ID must be a non-negative integer");
        }
        if (after == null)
            return 0;
        if (after < 0)
            throw new IllegalArgumentException("after must not be negative");
        return after;
    }

    public static <T> Flux<ServerSentEvent<T>> adapt(List<TaskRunEvent> events, Function<TaskRunEvent, T> payload) {
        Objects.requireNonNull(events, "events");
        Objects.requireNonNull(payload, "payload");
        return Flux.fromIterable(events)
            .map(event -> ServerSentEvent.<T>builder()
                .id(Long.toString(event.cursor()))
                .event("task")
                .data(payload.apply(event))
                .build());
    }

}
