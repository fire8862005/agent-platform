package quick.start.boot.agentplatform.state;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class TaskStatePatchToolSupportTest {

    @Test
    void mapsEveryPatchOutcomeToTheSameToolResponseContract() {
        var snapshot = new TaskSnapshot<>(7, "current");

        assertThat(TaskStatePatchToolSupport
            .toToolResult(new TaskStatePatchResult.Applied<>(snapshot, Optional.of("rebased"))))
            .isEqualTo(Map.of("status", "applied", "version", 7L, "rebaseReason", "rebased"));
        assertThat(TaskStatePatchToolSupport
            .toToolResult(new TaskStatePatchResult.ClarificationRequired<>(snapshot, List.of("which date?"))))
            .isEqualTo(Map.of("status", "clarification_required", "questions", List.of("which date?")));
        assertThat(TaskStatePatchToolSupport
            .toToolResult(new TaskStatePatchResult.Conflict<>(snapshot, List.of("date"), "changed")))
            .isEqualTo(Map.of("status", "conflict", "version", 7L, "fields", List.of("date"), "reason", "changed"));
        assertThat(TaskStatePatchToolSupport.toToolResult(new TaskStatePatchResult.Rejected<>(snapshot, "invalid")))
            .isEqualTo(Map.of("status", "rejected", "version", 7L, "reason", "invalid"));
    }

    @Test
    void rejectsMissingTaskContextAndBlankInput() {
        assertThatIllegalArgumentException().isThrownBy(() -> TaskStatePatchToolSupport.authorize("{}", null))
            .withMessage("task context required");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> TaskStatePatchToolSupport.authorize(" ", new ToolContext(Map.of())))
            .withMessage("tool input is required");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> TaskStatePatchToolSupport.authorize(null, new ToolContext(Map.of())))
            .withMessage("tool input is required");
    }

}
