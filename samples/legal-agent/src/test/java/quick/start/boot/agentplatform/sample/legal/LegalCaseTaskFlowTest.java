package quick.start.boot.agentplatform.sample.legal;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import quick.start.boot.agentplatform.state.JdbcTaskRunStore;
import quick.start.boot.agentplatform.state.TaskKey;
import quick.start.boot.agentplatform.state.TaskRunStatus;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LegalCaseTaskFlowTest {

    private static final TaskKey KEY = new TaskKey("legal-tenant", "case-owner", "case-1042");

    @Test
    void intakeCanWaitAcrossStoreRecreationThenResumeThroughHumanReview() {
        var jdbc = database("legal-case-lifecycle");
        var flow = new LegalCaseTaskFlow(
                new JdbcTaskRunStore<>(jdbc, new ObjectMapper(), LegalCaseTaskFlow.State.class),
                "sample-" + java.util.UUID.randomUUID(), java.time.Duration.ofSeconds(30));
        var created = flow.create(KEY, "case-1042", "created");
        var running = flow.begin(KEY, created, "started");
        var waiting = flow.requestMaterials(KEY, running, "materials", "请补充案件材料。", "input-requested");

        var restarted = new LegalCaseTaskFlow(
                new JdbcTaskRunStore<>(jdbc, new ObjectMapper(), LegalCaseTaskFlow.State.class),
                "sample-" + java.util.UUID.randomUUID(), java.time.Duration.ofSeconds(30));
        var restored = restarted.load(KEY);
        assertThat(restored.status()).isEqualTo(TaskRunStatus.WAITING_FOR_INPUT);
        assertThat(restored.pendingInteraction().id()).isEqualTo("materials");

        var analyzing = restarted.submitMaterials(KEY, "materials", "sha256:case-docs");
        var review = restarted.requestReview(KEY, analyzing, "review", "确认案件目标后继续分析。", "review-requested");
        var approved = restarted.decideReview(KEY, review, "review", true, "review-approved");
        var complete = restarted.complete(KEY, approved, "completed");

        assertThat(waiting.eventCursor()).isEqualTo(3);
        assertThat(complete.status()).isEqualTo(TaskRunStatus.COMPLETED);
        assertThat(complete.state().stage()).isEqualTo(LegalCaseTaskFlow.Stage.COMPLETED);
        assertThat(restarted.eventsAfter(KEY, 0, 100)).extracting("eventType")
            .contains("CASE_MATERIALS_REQUESTED", "CASE_MATERIALS_RECEIVED", "CASE_REVIEW_APPROVED");
    }

    @Test
    void rejectedHumanReviewCannotCompleteTheCaseRun() {
        var flow = new LegalCaseTaskFlow(
                new JdbcTaskRunStore<>(database("legal-case-rejected"), new ObjectMapper(),
                        LegalCaseTaskFlow.State.class),
                "sample-" + java.util.UUID.randomUUID(), java.time.Duration.ofSeconds(30));
        var run = flow.begin(KEY, flow.create(KEY, "case-1042", "created"), "started");
        run = flow.requestMaterials(KEY, run, "materials", "请补充案件材料。", "input-requested");
        run = flow.submitMaterials(KEY, "materials", "sha256:case-docs");
        run = flow.requestReview(KEY, run, "review", "确认案件目标后继续分析。", "review-requested");
        var rejected = flow.decideReview(KEY, run, "review", false, "review-rejected");

        assertThat(rejected.status()).isEqualTo(TaskRunStatus.CANCELLED);
        assertThat(rejected.state().stage()).isEqualTo(LegalCaseTaskFlow.Stage.REJECTED);
        var terminal = rejected;
        assertThatThrownBy(() -> flow.complete(KEY, terminal, "invalid-completion"))
            .isInstanceOf(IllegalStateException.class);
    }

    private JdbcTemplate database(String name) {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("task-state-schema.sql")).execute(source);
        return new JdbcTemplate(source);
    }

}
