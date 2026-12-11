package quick.start.boot.agentplatform.sample.legal;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AgentStreamExecution;
import quick.start.boot.agentplatform.state.TaskKey;
import quick.start.boot.agentplatform.state.TaskRunEventData;
import quick.start.boot.agentplatform.state.TaskRunEvent;
import quick.start.boot.agentplatform.state.TaskRunInteraction;
import quick.start.boot.agentplatform.state.TaskRunSnapshot;
import quick.start.boot.agentplatform.state.TaskRunStatus;
import quick.start.boot.agentplatform.state.TaskRunStore;
import quick.start.boot.agentplatform.state.TaskRunLifecycle;
import quick.start.boot.agentplatform.state.TaskRunStreamSupport;
import reactor.core.publisher.Flux;

/**
 * 法律案例样例的任务生命周期。用户身份、案件规则和 Agent 调用时机由应用决定。
 */
public final class LegalCaseTaskFlow {

    private final TaskRunLifecycle<State> lifecycle;

    private final TaskRunStreamSupport<State> streams;

    public LegalCaseTaskFlow(TaskRunStore<State> runs, String owner, java.time.Duration lifetime) {
        lifecycle = new TaskRunLifecycle<>(runs);
        streams = new TaskRunStreamSupport<>(runs, owner, lifetime);
    }

    public TaskRunSnapshot<State> create(TaskKey key, String caseId, String eventId) {
        return lifecycle.create(key, new State(caseId, Stage.INTAKE, null), eventId);
    }

    public TaskRunSnapshot<State> load(TaskKey key) {
        return lifecycle.load(key);
    }

    public TaskRunSnapshot<State> begin(TaskKey key, TaskRunSnapshot<State> observed, String eventId) {
        require(observed, TaskRunStatus.CREATED, Stage.INTAKE);
        return lifecycle.transition(key, observed, TaskRunStatus.RUNNING, observed.state(), null,
                List.of(new TaskRunEventData(eventId, "RUN_STARTED", observed.state().caseId())));
    }

    public TaskRunSnapshot<State> requestMaterials(TaskKey key, TaskRunSnapshot<State> observed, String interactionId,
            String prompt, String eventId) {
        require(observed, TaskRunStatus.RUNNING, Stage.INTAKE);
        return lifecycle.transition(key, observed, TaskRunStatus.WAITING_FOR_INPUT, observed.state(),
                TaskRunInteraction.input(interactionId, prompt),
                List.of(new TaskRunEventData(eventId, "CASE_MATERIALS_REQUESTED", interactionId)));
    }

    /** * 应用先校验并保存材料，再恢复任务。 */
    public TaskRunSnapshot<State> submitMaterials(TaskKey key, String interactionId, String materialsReference) {
        return lifecycle.resumeInput(key, interactionId, observed -> materialsReceived(observed, materialsReference),
                "CASE_MATERIALS_RECEIVED", interactionId);
    }

    public TaskRunSnapshot<State> requestReview(TaskKey key, TaskRunSnapshot<State> observed, String interactionId,
            String prompt, String eventId) {
        return transition(key, observed, reviewRequested(observed, interactionId, prompt, eventId));
    }

    /** 使用受管工具退出信号；分析中断保留 RUNNING，等待可信入口核对材料与后续处置。 */
    public Flux<AgentStreamEvent> analyzeMaterials(TaskKey key, String interactionId, String materialsReference,
            Supplier<AgentStreamExecution> analysis) {
        Objects.requireNonNull(analysis, "analysis");
        return streams.resumeInput(key, interactionId, observed -> materialsReceived(observed, materialsReference),
                "CASE_MATERIALS_RECEIVED", interactionId,
                started -> TaskRunStreamSupport.ManagedExecution.from(analysis.get()), (started, answer) -> {
                    var reviewId = UUID.randomUUID().toString();
                    return reviewRequested(started, reviewId, "确认案件分析后继续。", reviewId);
                }, (claimed, current, termination) -> null);
    }

    public TaskRunSnapshot<State> decideReview(TaskKey key, TaskRunSnapshot<State> observed, String interactionId,
            boolean approved, String eventId) {
        requirePending(observed, TaskRunStatus.WAITING_FOR_APPROVAL, interactionId);
        var nextStatus = approved ? TaskRunStatus.RUNNING : TaskRunStatus.CANCELLED;
        var nextStage = approved ? Stage.APPROVED : Stage.REJECTED;
        var next = new State(observed.state().caseId(), nextStage, observed.state().materialsReference());
        var eventType = approved ? "CASE_REVIEW_APPROVED" : "CASE_REVIEW_REJECTED";
        return lifecycle.transition(key, observed, nextStatus, next, null,
                List.of(new TaskRunEventData(eventId, eventType, interactionId)));
    }

    public TaskRunSnapshot<State> complete(TaskKey key, TaskRunSnapshot<State> observed, String eventId) {
        require(observed, TaskRunStatus.RUNNING, Stage.APPROVED);
        var next = new State(observed.state().caseId(), Stage.COMPLETED, observed.state().materialsReference());
        return lifecycle.transition(key, observed, TaskRunStatus.COMPLETED, next, null,
                List.of(new TaskRunEventData(eventId, "CASE_ANALYSIS_COMPLETED", observed.state().caseId())));
    }

    public List<TaskRunEvent> eventsAfter(TaskKey key, long cursor, int limit) {
        return lifecycle.eventsAfter(key, cursor, limit);
    }

    private static State materialsReceived(TaskRunSnapshot<State> observed, String materialsReference) {
        require(observed, TaskRunStatus.WAITING_FOR_INPUT, Stage.INTAKE);
        return new State(observed.state().caseId(), Stage.ANALYZING, materialsReference);
    }

    private static TaskRunStreamSupport.Update<State> reviewRequested(TaskRunSnapshot<State> observed,
            String interactionId, String prompt, String eventId) {
        require(observed, TaskRunStatus.RUNNING, Stage.ANALYZING);
        var next = new State(observed.state().caseId(), Stage.REVIEW, observed.state().materialsReference());
        return new TaskRunStreamSupport.Update<>(TaskRunStatus.WAITING_FOR_APPROVAL, next,
                TaskRunInteraction.approval(interactionId, prompt),
                List.of(new TaskRunEventData(eventId, "CASE_REVIEW_REQUESTED", interactionId)));
    }

    private TaskRunSnapshot<State> transition(TaskKey key, TaskRunSnapshot<State> observed,
            TaskRunStreamSupport.Update<State> update) {
        return lifecycle.transition(key, observed, update.status(), update.state(), update.pendingInteraction(),
                update.events());
    }

    private static void require(TaskRunSnapshot<State> observed, TaskRunStatus status, Stage stage) {
        Objects.requireNonNull(observed, "observed");
        if (observed.status() != status || observed.state().stage() != stage)
            throw new IllegalStateException("legal case run is not in the required state");
    }

    private static void requirePending(TaskRunSnapshot<State> observed, TaskRunStatus status, String interactionId) {
        TaskRunLifecycle.requirePending(observed, status, interactionId,
                "response does not match the pending legal case interaction");
    }

    public enum Stage {

        INTAKE, ANALYZING, REVIEW, APPROVED, REJECTED, COMPLETED

    }

    public record State(String caseId, Stage stage, String materialsReference) {

        public State {
            if (caseId == null || caseId.isBlank())
                throw new IllegalArgumentException("caseId must not be blank");
            Objects.requireNonNull(stage, "stage");
            if (stage != Stage.INTAKE && (materialsReference == null || materialsReference.isBlank()))
                throw new IllegalArgumentException("materialsReference is required after intake");
        }

    }

}
