package quick.start.boot.agentplatform.sample.booking;

import java.nio.file.Path;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import tools.jackson.databind.ObjectMapper;
import quick.start.boot.agentplatform.state.JdbcTaskRunStore;
import quick.start.boot.agentplatform.state.TaskKey;
import quick.start.boot.agentplatform.state.TaskRunStatus;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BookingRunFlowTest {

    private static final TaskKey RUN_KEY = new TaskKey("tenant", "subject", "booking-run");

    @TempDir
    Path directory;

    @Test
    void approvalSurvivesStoreRecreationAndEventsResumeFromCursor() {
        var initialFlow = flow();
        var created = initialFlow.start(RUN_KEY, "booking-task", "run-created");
        var waitingForInput = initialFlow.requestInput(RUN_KEY, created, "trip-details", "请提供出行日期和路线",
                "input-requested");
        var running = initialFlow.submitInput(RUN_KEY, "trip-details");
        assertThatThrownBy(() -> initialFlow.complete(RUN_KEY, running, "premature-completion"))
            .isInstanceOf(IllegalStateException.class);
        var waiting = initialFlow.requestApproval(RUN_KEY, running, "approval-1", "确认提交已报价方案", "approval-requested");
        assertThatThrownBy(
                () -> initialFlow.requestInput(RUN_KEY, waiting, "late-input", "补充信息", "late-input-requested"))
            .isInstanceOf(IllegalStateException.class);

        var resumedFlow = flow();
        var recovered = resumedFlow.load(RUN_KEY);
        assertThat(recovered).isEqualTo(waiting);
        assertThat(recovered.status()).isEqualTo(TaskRunStatus.WAITING_FOR_APPROVAL);
        assertThat(recovered.pendingInteraction().id()).isEqualTo("approval-1");

        var approved = resumedFlow.decideApproval(RUN_KEY, recovered, "approval-1", true, "approval-granted");
        var completed = resumedFlow.complete(RUN_KEY, approved, "booking-completed");

        assertThat(completed.status()).isEqualTo(TaskRunStatus.COMPLETED);
        assertThat(resumedFlow.eventsAfter(RUN_KEY, 0, 3)).extracting("eventType")
            .containsExactly("TASK_CREATED", "INPUT_REQUESTED", "INPUT_RECEIVED");
        var secondPage = resumedFlow.eventsAfter(RUN_KEY, 3, 3);
        assertThat(secondPage).extracting("eventType")
            .containsExactly("APPROVAL_REQUESTED", "APPROVAL_GRANTED", "BOOKING_COMPLETED");
        assertThat(secondPage).extracting("payload").containsExactly("approval-1", "approval-1", "booking-task");
        assertThat(secondPage.getLast().cursor()).isEqualTo(completed.eventCursor());
    }

    @Test
    void cannotClaimTheSameInteractionTwice() {
        var flow = flow();
        var created = flow.start(RUN_KEY, "booking-task", "run-created");
        var waiting = flow.requestInput(RUN_KEY, created, "trip-details", "Details?", "input-requested");
        var first = flow.submitInput(RUN_KEY, "trip-details");

        assertThatThrownBy(() -> flow.submitInput(RUN_KEY, "trip-details"))
            .isInstanceOf(quick.start.boot.agentplatform.state.TaskRunLifecycle.StaleInteractionException.class);
        assertThat(flow.load(RUN_KEY)).isEqualTo(first);
        assertThat(flow.eventsAfter(RUN_KEY, waiting.eventCursor(), 10)).hasSize(1);
    }

    @Test
    void mismatchedApprovalCannotResumeAndRejectedApprovalCancelsRun() {
        var flow = flow();
        var created = flow.start(RUN_KEY, "booking-task", "run-created");
        var waitingForInput = flow.requestInput(RUN_KEY, created, "trip-details", "请提供出行日期和路线", "input-requested");
        var running = flow.submitInput(RUN_KEY, "trip-details");
        var waiting = flow.requestApproval(RUN_KEY, running, "approval-1", "确认提交已报价方案", "approval-requested");

        assertThatThrownBy(() -> flow.decideApproval(RUN_KEY, waiting, "another-approval", true, "wrong-response"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> flow.submitInput(RUN_KEY, "approval-1")).isInstanceOf(IllegalArgumentException.class);
        assertThat(flow.load(RUN_KEY).status()).isEqualTo(TaskRunStatus.WAITING_FOR_APPROVAL);

        assertThatThrownBy(() -> flow.complete(RUN_KEY, waiting, "premature-completion"))
            .isInstanceOf(IllegalStateException.class);

        var cancelled = flow.decideApproval(RUN_KEY, flow.load(RUN_KEY), "approval-1", false, "approval-rejected");
        assertThat(cancelled.status()).isEqualTo(TaskRunStatus.CANCELLED);
        assertThat(cancelled.pendingInteraction()).isNull();
    }

    @Test
    void runningTaskCanPauseAgainAndApprovedTaskCannotAskForInput() {
        var flow = flow();
        var created = flow.start(RUN_KEY, "booking-task", "run-created");
        var waiting = flow.requestInput(RUN_KEY, created, "trip-details", "请提供日期和路线", "input-requested");
        var running = flow.submitInput(RUN_KEY, "trip-details");
        var waitingAgain = flow.requestInput(RUN_KEY, running, "budget", "请补充预算", "budget-requested");

        assertThat(waitingAgain.pendingInteraction().id()).isEqualTo("budget");
        var runningAgain = flow.submitInput(RUN_KEY, "budget");
        var approval = flow.requestApproval(RUN_KEY, runningAgain, "approval-1", "确认提交", "approval-requested");
        var approved = flow.decideApproval(RUN_KEY, approval, "approval-1", true, "approval-granted");

        assertThatThrownBy(() -> flow.requestInput(RUN_KEY, approved, "late-input", "补充信息", "late-input-requested"))
            .isInstanceOf(IllegalStateException.class);
        var completed = flow.complete(RUN_KEY, approved, "booking-completed");
        assertThatThrownBy(() -> flow.complete(RUN_KEY, completed, "duplicate-completion"))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void recordsValidatedTaskStateChangesWithoutStoringConversationText() {
        var flow = flow();
        var created = flow.start(RUN_KEY, "booking-task", "run-created");
        var waiting = flow.requestInput(RUN_KEY, created, "input-1", "请描述出行条件", "input-requested");
        var running = flow.submitInput(RUN_KEY, "input-1");

        var updated = flow.recordTaskStateChange(RUN_KEY, running, 3, "task-updated");

        assertThat(updated.status()).isEqualTo(TaskRunStatus.RUNNING);
        assertThat(flow.eventsAfter(RUN_KEY, running.eventCursor(), 1)).singleElement().satisfies(event -> {
            assertThat(event.eventType()).isEqualTo("TASK_STATE_UPDATED");
            assertThat(event.payload()).isEqualTo("3");
        });
    }

    @Test
    void bookingDemoPersistsInteractionAndBookingOutcomeAcrossRepeatedRuns() throws Exception {
        var workspace = directory.resolve("demo");
        var workspaceArg = workspace.toString();
        var demo = new BookingRunDemo((file, resource) -> {
            var source = new JdbcDataSource();
            source.setURL("jdbc:h2:file:" + file);
            new ResourceDatabasePopulator(new ClassPathResource(resource)).execute(source);
            return new JdbcTemplate(source);
        });
        var waitingForInput = demo.execute(new String[] { "start", workspaceArg }, workspace);
        var waitingForApproval = demo.execute(new String[] { "answer", workspaceArg }, workspace);
        var completed = demo.execute(new String[] { "approve", workspaceArg }, workspace);
        var repeated = demo.execute(new String[] { "all", workspaceArg }, workspace);
        var defaultRun = demo.execute(new String[0], directory.resolve("default-run"));

        assertThatThrownBy(() -> demo.execute(new String[] { "unknown", workspaceArg }, workspace))
            .isInstanceOf(IllegalArgumentException.class);

        assertThat(waitingForInput.runStatus()).isEqualTo("WAITING_FOR_INPUT");
        assertThat(waitingForInput.bookingStatus()).isEqualTo("NOT_STARTED");
        assertThat(waitingForInput.pendingInteraction().prompt()).contains("日期、航线和预算");
        assertThat(waitingForApproval.runStatus()).isEqualTo("WAITING_FOR_APPROVAL");
        assertThat(waitingForApproval.bookingStatus()).isEqualTo("QUOTED");
        assertThat(waitingForApproval.pendingInteraction().type().name()).isEqualTo("APPROVAL");
        assertThat(completed.runStatus()).isEqualTo("COMPLETED");
        assertThat(completed.bookingStatus()).isEqualTo("BOOKED");
        assertThat(completed.events()).extracting("eventType")
            .containsExactly("TASK_CREATED", "INPUT_REQUESTED", "INPUT_RECEIVED", "APPROVAL_REQUESTED",
                    "APPROVAL_GRANTED", "BOOKING_COMPLETED");
        assertThat(repeated).isEqualTo(completed);
        assertThat(defaultRun.runStatus()).isEqualTo("COMPLETED");
    }

    private BookingRunFlow flow() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:file:" + directory.resolve("tasks").toAbsolutePath());
        new ResourceDatabasePopulator(new ClassPathResource("task-state-schema.sql")).execute(source);
        var runs = new JdbcTaskRunStore<>(new JdbcTemplate(source), new ObjectMapper(), BookingRunFlow.State.class);
        return new BookingRunFlow(runs, "sample-" + java.util.UUID.randomUUID(), java.time.Duration.ofSeconds(30));
    }

}
