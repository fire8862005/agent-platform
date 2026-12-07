package quick.start.boot.agentplatform.state;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.dao.DataAccessResourceFailureException;
import quick.start.boot.agentplatform.springai.tool.GuardedToolCallback;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaskStatePatchToolSupportTest {

    private static final TaskKey KEY = new TaskKey("tenant", "subject", "task");

    private static final ObjectMapper JSON = tools.jackson.databind.json.JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build();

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

    @Test
    void directToolMapsOnlyInvalidModelJsonAndAppliesTypedPatch() {
        var snapshot = new AtomicReference<>(new TaskSnapshot<>(4, new State("old")));
        var support = TaskAgentSupport.of(store(snapshot), current -> current.state().value());
        TaskStatePatchAccess<State, Change> access = support.statePatches(State.class,
                (observed, current, patch) -> new TaskStatePatchResolution.Apply<>(new State(patch.value())));
        var tool = TaskStatePatchToolSupport.directTool("change", "change", "{\"type\":\"object\"}", Change.class, JSON,
                access, new GuardedToolCallback.Limits(128, 512));
        var context = context(support, snapshot.get(), "change it");

        var rejected = JSON.readTree(tool.call("{", context));
        assertThat(rejected.path("status").asString()).isEqualTo("rejected");
        assertThat(rejected.path("version").asLong()).isEqualTo(4);
        assertThat(snapshot.get().state()).isEqualTo(new State("old"));

        var applied = JSON.readTree(tool.call("{\"value\":\"new\"}", context));
        assertThat(applied.path("status").asString()).isEqualTo("applied");
        assertThat(snapshot.get()).isEqualTo(new TaskSnapshot<>(5, new State("new")));
    }

    @Test
    void proposalToolUsesTrustedUserMessageAndValidatorSchema() {
        var snapshot = new AtomicReference<>(new TaskSnapshot<>(1, new State("old")));
        var support = TaskAgentSupport.of(store(snapshot), current -> current.state().value());
        TaskStatePatchAccess<State, Change> access = support.statePatches(State.class,
                (observed, current, patch) -> new TaskStatePatchResolution.Apply<>(new State(patch.value())));
        var validator = new TaskStatePatchProposalValidator<Change>(
                Map.of("value",
                        new TaskStatePatchProposalValidator.FieldDefinition("Value",
                                status -> "please provide a value")),
                values -> new Change(values.get("value")), List.of("please provide a value"));
        var tool = TaskStatePatchToolSupport.proposalTool("propose", "propose", validator, JSON, support, access,
                new GuardedToolCallback.Limits(1024, 512));
        var context = context(support, snapshot.get(), "change to new");

        assertThat(tool.getToolDefinition().inputSchema()).contains("value", "evidence", "status");
        for (var malformed : List.of("null", "{", "{} {}", "{\"value\":{\"status\":\"UNKNOWN\"}}")) {
            var invalid = JSON.readTree(tool.call(malformed, context));
            assertThat(invalid.path("status").asString()).isEqualTo("rejected");
            assertThat(invalid.path("code").asString()).isEqualTo("INVALID_PROPOSAL");
            assertThat(snapshot.get()).isEqualTo(new TaskSnapshot<>(1, new State("old")));
        }
        var rejected = JSON.readTree(tool
            .call("{\"value\":{\"status\":\"PROVIDED\",\"value\":\"new\",\"evidence\":\"not said\"}}", context));
        assertThat(rejected.path("status").asString()).isEqualTo("rejected");
        assertThat(rejected.path("code").asString()).isEqualTo("EVIDENCE_NOT_FOUND");
        assertThat(snapshot.get().version()).isEqualTo(1);

        var applied = JSON.readTree(
                tool.call("{\"value\":{\"status\":\"PROVIDED\",\"value\":\"new\",\"evidence\":\"new\"}}", context));
        assertThat(applied.path("status").asString()).isEqualTo("applied");
        assertThat(snapshot.get().state()).isEqualTo(new State("new"));
    }

    @Test
    void malformedJsonCannotHideMissingContextOrStorageFailure() {
        var snapshot = new AtomicReference<>(new TaskSnapshot<>(0, new State("old")));
        var support = TaskAgentSupport.of(store(snapshot), current -> current.state().value());
        TaskStatePatchAccess<State, Change> access = support.statePatches(State.class,
                (observed, current, patch) -> new TaskStatePatchResolution.Apply<>(new State(patch.value())));
        var tool = TaskStatePatchToolSupport.directTool("change", "change", "{}", Change.class, JSON, access,
                new GuardedToolCallback.Limits(128, 512));

        assertThatThrownBy(() -> tool.call("{")).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("trusted task context");

        var failingStore = new TaskStateStore<State>() {
            public TaskSnapshot<State> create(TaskKey key, State state) {
                throw new UnsupportedOperationException();
            }

            public TaskSnapshot<State> load(TaskKey key) {
                return snapshot.get();
            }

            public TaskSnapshot<State> save(TaskKey key, StateUpdate<State> update) {
                throw new DataAccessResourceFailureException("storage unavailable");
            }
        };
        var failingSupport = TaskAgentSupport.of(failingStore, current -> current.state().value());
        TaskStatePatchAccess<State, Change> failingAccess = failingSupport.statePatches(State.class,
                (observed, current, patch) -> new TaskStatePatchResolution.Apply<>(new State(patch.value())));
        var failingTool = TaskStatePatchToolSupport.directTool("change", "change", "{}", Change.class, JSON,
                failingAccess, new GuardedToolCallback.Limits(128, 512));

        assertThatThrownBy(
                () -> failingTool.call("{\"value\":\"new\"}", context(failingSupport, snapshot.get(), "change")))
            .isInstanceOf(DataAccessResourceFailureException.class)
            .hasMessage("storage unavailable");
    }

    private static ToolContext context(TaskAgentSupport<State> support, TaskSnapshot<State> snapshot, String message) {
        var slot = new TaskStateSlot();
        slot.refresh(snapshot);
        return new ToolContext(support.taskContext(KEY, message, slot));
    }

    private static TaskStateStore<State> store(AtomicReference<TaskSnapshot<State>> snapshot) {
        return new TaskStateStore<>() {
            public TaskSnapshot<State> create(TaskKey key, State state) {
                throw new UnsupportedOperationException();
            }

            public TaskSnapshot<State> load(TaskKey key) {
                assertThat(key).isEqualTo(KEY);
                return snapshot.get();
            }

            public TaskSnapshot<State> save(TaskKey key, StateUpdate<State> update) {
                var current = snapshot.get();
                if (current.version() != update.expectedVersion())
                    throw new org.springframework.dao.OptimisticLockingFailureException("stale");
                var saved = new TaskSnapshot<>(current.version() + 1, update.state());
                snapshot.set(saved);
                return saved;
            }
        };
    }

    private record State(String value) {
    }

    private record Change(String value) {
    }

}
