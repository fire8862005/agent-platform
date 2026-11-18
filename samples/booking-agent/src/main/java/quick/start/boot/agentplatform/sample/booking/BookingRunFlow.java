package quick.start.boot.agentplatform.sample.booking;

import java.util.Objects;
import quick.start.boot.agentplatform.state.TaskKey;
import quick.start.boot.agentplatform.state.TaskRunEvent;
import quick.start.boot.agentplatform.state.TaskRunInteraction;
import quick.start.boot.agentplatform.state.TaskRunSnapshot;
import quick.start.boot.agentplatform.state.TaskRunStatus;
import quick.start.boot.agentplatform.state.TaskRunStore;
import quick.start.boot.agentplatform.state.TaskRunLifecycle;

/** Sample application boundary that parks booking work for input or approval. */
public final class BookingRunFlow {

    private final TaskRunStore<State> runs;

    private final TaskRunLifecycle<State> lifecycle;

    public BookingRunFlow(TaskRunStore<State> runs) {
        this.runs = Objects.requireNonNull(runs, "runs");
        lifecycle = new TaskRunLifecycle<>(runs);
    }

    public TaskRunSnapshot<State> start(TaskKey key, String bookingTaskId, String eventId) {
        return lifecycle.create(key, new State(bookingTaskId, Decision.NOT_REQUESTED), eventId);
    }

    public TaskRunSnapshot<State> load(TaskKey key) {
        return lifecycle.load(key);
    }

    public TaskRunSnapshot<State> begin(TaskKey key, TaskRunSnapshot<State> observed, String eventId) {
        requireStatus(observed, TaskRunStatus.CREATED, Decision.NOT_REQUESTED);
        return lifecycle.transition(key, observed, TaskRunStatus.RUNNING, observed.state(), null, eventId,
                "RUN_STARTED", observed.state().bookingTaskId());
    }

    public TaskRunSnapshot<State> recordTaskStateChange(TaskKey key, TaskRunSnapshot<State> observed,
            long taskStateVersion, String eventId) {
        requireStatus(observed, TaskRunStatus.RUNNING, Decision.NOT_REQUESTED);
        if (taskStateVersion < 0)
            throw new IllegalArgumentException("taskStateVersion must not be negative");
        return lifecycle.transition(key, observed, TaskRunStatus.RUNNING, observed.state(), null, eventId,
                "TASK_STATE_UPDATED", Long.toString(taskStateVersion));
    }

    public TaskRunSnapshot<State> requestInput(TaskKey key, TaskRunSnapshot<State> observed, String interactionId,
            String prompt, String eventId) {
        Objects.requireNonNull(observed, "observed");
        if ((observed.status() != TaskRunStatus.CREATED && observed.status() != TaskRunStatus.RUNNING)
                || observed.state().decision() != Decision.NOT_REQUESTED)
            throw new IllegalStateException("booking run cannot request input in its current state");
        var pending = TaskRunInteraction.input(interactionId, prompt);
        return lifecycle.transition(key, observed, TaskRunStatus.WAITING_FOR_INPUT, observed.state(), pending, eventId,
                "INPUT_REQUESTED", interactionId);
    }

    public TaskRunSnapshot<State> submitInput(TaskKey key, TaskRunSnapshot<State> observed, String interactionId,
            String eventId) {
        // The application validates and persists the answer in its domain store before
        // resuming this run.
        requirePending(observed, TaskRunStatus.WAITING_FOR_INPUT, interactionId);
        return lifecycle.transition(key, observed, TaskRunStatus.RUNNING, observed.state(), null, eventId,
                "INPUT_RECEIVED", interactionId);
    }

    public TaskRunSnapshot<State> requestApproval(TaskKey key, TaskRunSnapshot<State> observed, String interactionId,
            String prompt, String eventId) {
        requireStatus(observed, TaskRunStatus.RUNNING, Decision.NOT_REQUESTED);
        var pending = TaskRunInteraction.approval(interactionId, prompt);
        return lifecycle.transition(key, observed, TaskRunStatus.WAITING_FOR_APPROVAL, observed.state(), pending,
                eventId, "APPROVAL_REQUESTED", interactionId);
    }

    public TaskRunSnapshot<State> decideApproval(TaskKey key, TaskRunSnapshot<State> observed, String interactionId,
            boolean approved, String eventId) {
        requirePending(observed, TaskRunStatus.WAITING_FOR_APPROVAL, interactionId);
        var decision = approved ? Decision.APPROVED : Decision.REJECTED;
        var status = approved ? TaskRunStatus.RUNNING : TaskRunStatus.CANCELLED;
        String eventType = approved ? "APPROVAL_GRANTED" : "APPROVAL_REJECTED";
        return lifecycle.transition(key, observed, status, new State(observed.state().bookingTaskId(), decision), null,
                eventId, eventType, interactionId);
    }

    public TaskRunSnapshot<State> complete(TaskKey key, TaskRunSnapshot<State> observed, String eventId) {
        requireStatus(observed, TaskRunStatus.RUNNING, Decision.APPROVED);
        return lifecycle.transition(key, observed, TaskRunStatus.COMPLETED, observed.state(), null, eventId,
                "BOOKING_COMPLETED", observed.state().bookingTaskId());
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
