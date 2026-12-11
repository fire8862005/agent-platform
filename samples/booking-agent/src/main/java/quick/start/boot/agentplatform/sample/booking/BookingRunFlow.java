package quick.start.boot.agentplatform.sample.booking;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.time.Duration;
import quick.start.boot.agentplatform.state.TaskKey;
import quick.start.boot.agentplatform.state.TaskRunEvent;
import quick.start.boot.agentplatform.state.TaskRunInteraction;
import quick.start.boot.agentplatform.state.TaskRunSnapshot;
import quick.start.boot.agentplatform.state.TaskRunStatus;
import quick.start.boot.agentplatform.state.TaskRunStore;
import quick.start.boot.agentplatform.state.TaskRunLifecycle;
import quick.start.boot.agentplatform.state.TaskRunEventData;
import quick.start.boot.agentplatform.state.TaskRunStreamSupport;

/** * 预订样例的应用入口，在需要补充输入或审批时暂停任务。 */
public final class BookingRunFlow {

    private final TaskRunLifecycle<State> lifecycle;

    private final TaskRunStreamSupport<State> streams;

    public TaskRunStreamSupport<State> streams() {
        return streams;
    }

    public BookingRunFlow(TaskRunStore<State> runs, String owner, Duration lifetime) {
        Objects.requireNonNull(runs, "runs");
        lifecycle = new TaskRunLifecycle<>(runs);
        streams = new TaskRunStreamSupport<>(runs, owner, lifetime);
    }

    public TaskRunSnapshot<State> recoverExpired(TaskKey key, String interactionId, String prompt) {
        return streams.recoverExpired(key, observed -> {
            requireStatus(observed, TaskRunStatus.RUNNING, Decision.NOT_REQUESTED);
            return new TaskRunStreamSupport.Update<>(TaskRunStatus.WAITING_FOR_INPUT, observed.state(),
                    TaskRunInteraction.input(interactionId, prompt),
                    List.of(new TaskRunEventData(interactionId, "RUN_INTERRUPTED", interactionId)));
        });
    }

    public TaskRunSnapshot<State> start(TaskKey key, String bookingTaskId, String eventId) {
        return lifecycle.create(key, new State(bookingTaskId, Decision.NOT_REQUESTED), eventId);
    }

    public TaskRunSnapshot<State> load(TaskKey key) {
        return lifecycle.load(key);
    }

    public TaskRunSnapshot<State> begin(TaskKey key, TaskRunSnapshot<State> observed, String eventId) {
        return advance(key, observed, TaskRunStatus.CREATED, Decision.NOT_REQUESTED, TaskRunStatus.RUNNING, eventId,
                "RUN_STARTED");
    }

    public TaskRunSnapshot<State> recordTaskStateChange(TaskKey key, TaskRunSnapshot<State> observed,
            long taskStateVersion, String eventId) {
        requireStatus(observed, TaskRunStatus.RUNNING, Decision.NOT_REQUESTED);
        if (taskStateVersion < 0)
            throw new IllegalArgumentException("taskStateVersion must not be negative");
        return lifecycle.transition(key, observed, TaskRunStatus.RUNNING, observed.state(), null,
                List.of(new TaskRunEventData(eventId, "TASK_STATE_UPDATED", Long.toString(taskStateVersion))));
    }

    public TaskRunSnapshot<State> requestInput(TaskKey key, TaskRunSnapshot<State> observed, String interactionId,
            String prompt, String eventId) {
        Objects.requireNonNull(observed, "observed");
        if ((observed.status() != TaskRunStatus.CREATED && observed.status() != TaskRunStatus.RUNNING)
                || observed.state().decision() != Decision.NOT_REQUESTED)
            throw new IllegalStateException("booking run cannot request input in its current state");
        var pending = TaskRunInteraction.input(interactionId, prompt);
        return lifecycle.transition(key, observed, TaskRunStatus.WAITING_FOR_INPUT, observed.state(), pending,
                List.of(new TaskRunEventData(eventId, "INPUT_REQUESTED", interactionId)));
    }

    /**
     * 计算流结束后的停放决定，不写存储；只有仍匹配本轮认领快照时才返回决定。
     */
    public TaskRunStreamSupport.Update<State> parkForInput(TaskRunSnapshot<State> claimed,
            TaskRunSnapshot<State> current, long observedTaskVersion, long latestTaskVersion, String interactionId,
            String prompt) {
        Objects.requireNonNull(claimed, "claimed");
        Objects.requireNonNull(current, "current");
        if (current.status() != TaskRunStatus.RUNNING || current.version() != claimed.version())
            return null;
        requireStatus(claimed, TaskRunStatus.RUNNING, Decision.NOT_REQUESTED);
        if (observedTaskVersion < 0 || latestTaskVersion < 0)
            throw new IllegalArgumentException("task state versions must not be negative");

        var events = new ArrayList<TaskRunEventData>();
        if (latestTaskVersion != observedTaskVersion)
            events.add(new TaskRunEventData(interactionId + "-state", "TASK_STATE_UPDATED",
                    Long.toString(latestTaskVersion)));
        events.add(new TaskRunEventData(interactionId, "INPUT_REQUESTED", interactionId));
        return new TaskRunStreamSupport.Update<>(TaskRunStatus.WAITING_FOR_INPUT, claimed.state(),
                TaskRunInteraction.input(interactionId, prompt), List.copyOf(events));
    }

    public TaskRunSnapshot<State> submitInput(TaskKey key, String interactionId) {
        return lifecycle.resumeInput(key, interactionId, TaskRunSnapshot::state, "INPUT_RECEIVED", interactionId);
    }

    public TaskRunSnapshot<State> requestApproval(TaskKey key, TaskRunSnapshot<State> observed, String interactionId,
            String prompt, String eventId) {
        requireStatus(observed, TaskRunStatus.RUNNING, Decision.NOT_REQUESTED);
        var pending = TaskRunInteraction.approval(interactionId, prompt);
        return lifecycle.transition(key, observed, TaskRunStatus.WAITING_FOR_APPROVAL, observed.state(), pending,
                List.of(new TaskRunEventData(eventId, "APPROVAL_REQUESTED", interactionId)));
    }

    public TaskRunSnapshot<State> decideApproval(TaskKey key, TaskRunSnapshot<State> observed, String interactionId,
            boolean approved, String eventId) {
        requirePending(observed, TaskRunStatus.WAITING_FOR_APPROVAL, interactionId);
        var decision = approved ? Decision.APPROVED : Decision.REJECTED;
        var status = approved ? TaskRunStatus.RUNNING : TaskRunStatus.CANCELLED;
        String eventType = approved ? "APPROVAL_GRANTED" : "APPROVAL_REJECTED";
        return lifecycle.transition(key, observed, status, new State(observed.state().bookingTaskId(), decision), null,
                List.of(new TaskRunEventData(eventId, eventType, interactionId)));
    }

    public TaskRunSnapshot<State> complete(TaskKey key, TaskRunSnapshot<State> observed, String eventId) {
        return advance(key, observed, TaskRunStatus.RUNNING, Decision.APPROVED, TaskRunStatus.COMPLETED, eventId,
                "BOOKING_COMPLETED");
    }

    private TaskRunSnapshot<State> advance(TaskKey key, TaskRunSnapshot<State> observed, TaskRunStatus requiredStatus,
            Decision requiredDecision, TaskRunStatus next, String eventId, String eventType) {
        requireStatus(observed, requiredStatus, requiredDecision);
        return lifecycle.transition(key, observed, next, observed.state(), null,
                List.of(new TaskRunEventData(eventId, eventType, observed.state().bookingTaskId())));
    }

    public java.util.List<TaskRunEvent> eventsAfter(TaskKey key, long cursor, int limit) {
        return lifecycle.eventsAfter(key, cursor, limit);
    }

    private static void requirePending(TaskRunSnapshot<State> snapshot, TaskRunStatus status, String interactionId) {
        TaskRunLifecycle.requirePending(snapshot, status, interactionId,
                "response does not match the pending booking interaction");
    }

    private static void requireStatus(TaskRunSnapshot<State> snapshot, TaskRunStatus status, Decision decision) {
        Objects.requireNonNull(snapshot, "observed");
        if (snapshot.status() != status || snapshot.state().decision() != decision)
            throw new IllegalStateException("booking run is not ready for this transition");
    }

    public enum Decision {

        NOT_REQUESTED, APPROVED, REJECTED

    }

    public record State(String bookingTaskId, Decision decision) {
        public State {
            Objects.requireNonNull(bookingTaskId, "bookingTaskId");
            Objects.requireNonNull(decision, "decision");
            if (bookingTaskId.isBlank() || bookingTaskId.length() > 128)
                throw new IllegalArgumentException("bookingTaskId must contain 1..128 characters");
        }
    }

}
