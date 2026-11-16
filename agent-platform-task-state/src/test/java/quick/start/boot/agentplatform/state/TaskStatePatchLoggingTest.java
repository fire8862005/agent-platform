package quick.start.boot.agentplatform.state;

import java.util.List;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TaskStatePatchLoggingTest {

    private static final TaskKey KEY = new TaskKey("private-tenant", "private-subject", "task\nFORGED");

    private final Logger logger = (Logger) LoggerFactory.getLogger("quick.start.boot.agentplatform.state");

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    private Level previousLevel;

    private boolean previousAdditive;

    @BeforeEach
    void capture() {
        previousLevel = logger.getLevel();
        previousAdditive = logger.isAdditive();
        logger.setLevel(Level.DEBUG);
        logger.setAdditive(false);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void restore() {
        logger.detachAppender(appender);
        appender.stop();
        logger.setLevel(previousLevel);
        logger.setAdditive(previousAdditive);
    }

    @Test
    void exposesReviewOutcomesAndVersionsWithoutBusinessDetails() {
        var observed = new TaskSnapshot<>(4, "private-state");
        TaskStateStore<String> store = mock(TaskStateStore.class);
        when(store.load(KEY)).thenReturn(observed);
        when(store.save(eq(KEY), any())).thenReturn(new TaskSnapshot<>(5, "private-next-state"));
        List<TaskStatePatchResolution<String>> decisions = List.of(
                new TaskStatePatchResolution.Apply<>("private-next-state"),
                new TaskStatePatchResolution.Rebase<>("private-next-state", "private-rebase-reason"),
                new TaskStatePatchResolution.ClarificationRequired<>(List.of("private-question")),
                new TaskStatePatchResolution.Conflict<>(List.of("private-field"), "private-conflict-reason"),
                new TaskStatePatchResolution.Rejected<>("private-rejection-reason"));

        for (var decision : decisions) {
            var coordinator = new TaskStatePatchCoordinator<String, String>(store,
                    (base, current, changes) -> decision);
            coordinator.apply(KEY, observed, new TaskStatePatch<>(4, "private-patch"));
        }

        assertThat(logs())
            .contains("agent.state.patch.applied", "savedVersion=5", "rebased=true", "agent.state.patch.clarify",
                    "questionCount=1", "agent.state.patch.conflict", "fieldCount=1", "agent.state.patch.rejected",
                    "taskId=task_FORGED")
            .doesNotContain("private-", "\nFORGED");
        assertThat(appender.list).allSatisfy(event -> assertThat(event.getThrowableProxy()).isNull());
    }

    @Test
    void preservesFailuresAndConcurrentConflictsWithoutLoggingExceptionMessages() {
        var observed = new TaskSnapshot<>(4, "private-state");
        TaskStateStore<String> store = mock(TaskStateStore.class);
        when(store.load(KEY)).thenReturn(observed);
        var failure = new IllegalArgumentException("private-review-error");
        var failing = new TaskStatePatchCoordinator<String, String>(store, (base, current, changes) -> {
            throw failure;
        });

        assertThatThrownBy(() -> failing.apply(KEY, observed, new TaskStatePatch<>(4, "private-patch")))
            .isSameAs(failure);
        when(store.save(eq(KEY), any())).thenThrow(new OptimisticLockingFailureException("private-save-error"));
        var racing = new TaskStatePatchCoordinator<String, String>(store,
                (base, current, changes) -> new TaskStatePatchResolution.Apply<>(changes));
        assertThat(racing.apply(KEY, observed, new TaskStatePatch<>(4, "private-patch")))
            .isInstanceOf(TaskStatePatchResult.Conflict.class);

        assertThat(logs())
            .contains("agent.state.patch.failed", "errorType=java.lang.IllegalArgumentException",
                    "reason=concurrent_save", "expectedVersion=4")
            .doesNotContain("private-");
    }

    private String logs() {
        return String.join("\n", appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
    }

}
