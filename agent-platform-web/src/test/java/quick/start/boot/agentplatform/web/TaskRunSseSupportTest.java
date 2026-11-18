package quick.start.boot.agentplatform.web;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import quick.start.boot.agentplatform.state.TaskRunEvent;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaskRunSseSupportTest {

    @Test
    void lastEventIdTakesPrecedenceAndInvalidCursorsAreRejected() {
        assertThat(TaskRunSseSupport.parseCursor("7", 2L)).isEqualTo(7);
        assertThat(TaskRunSseSupport.parseCursor(null, 2L)).isEqualTo(2);
        assertThat(TaskRunSseSupport.parseCursor(null, null)).isZero();
        assertThatThrownBy(() -> TaskRunSseSupport.parseCursor("bad", null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TaskRunSseSupport.parseCursor(null, -1L)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void mapsDurableEventsToSseWithoutLeakingEventPayload() {
        var event = new TaskRunEvent(8, "private-event-id", "TASK_UPDATED", "private input", 5,
                Instant.parse("2030-01-01T00:00:00Z"));

        var emitted = TaskRunSseSupport.adapt(List.of(event), ignored -> "safe summary").collectList().block();

        assertThat(emitted).singleElement().satisfies(sse -> {
            assertThat(sse.id()).isEqualTo("8");
            assertThat(sse.event()).isEqualTo("task");
            assertThat(sse.data()).isEqualTo("safe summary");
            assertThat(sse.toString()).doesNotContain("private input", "private-event-id");
        });
    }

}
