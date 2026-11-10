package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.core.EvidenceTrace;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class DiagnosticLoggingTest {

    @Test
    void executionLogsAllowReconstructingDelegationWithoutBusinessMetadata(CapturedOutput output) {
        var root = new AgentExecution("sync", ObservationRegistry.NOOP, null,
                new ExecutionMetadata("agent", "private-conversation", "private-subject", "private-tenant", null),
                event -> {
                });
        var child = new AgentExecution("stream", ObservationRegistry.NOOP, root.observation(),
                ExecutionMetadata.empty(), event -> {
                }, root.context());
        root.completed(false, new EvidenceTrace());
        child.failed(new IllegalStateException("private-failure"), new EvidenceTrace());
        for (var execution : List.of(root, child)) {
            assertThat(output.getAll().lines().filter(line -> line.contains("executionId=" + execution.id())))
                .hasSize(2)
                .allSatisfy(line -> assertThat(line).contains("rootExecutionId=" + root.id(),
                        "parentExecutionId=" + execution.context().parentExecutionId(),
                        "depth=" + execution.context().depth()));
        }
        assertThat(output.getAll()).doesNotContain("private-");
    }

    @Test
    void cancellationFailuresIdentifyTheirExecutionAndRetainSecondaryLocations(CapturedOutput output) {
        var context = context("cancel-resource");
        var scope = new AgentLifecycleScope<String>(() -> new AgentExecutionLifecycle<>() {
            public void onCancel() {
                throw failure("cancel", "cancelAction");
            }

            public void close() {
                throw failure("close", "closeAction");
            }
        });
        scope.start(context);
        scope.cancel();
        scope.cancel();
        assertThat(output.getAll().lines().filter(line -> line.contains("agent.lifecycle.cancel.failed")))
            .singleElement()
            .satisfies(line -> assertThat(line).contains("executionId=cancel-resource", "cancelAction", "closeAction",
                    "suppressed"));
        context.preparation().register(() -> {
            throw failure("resource", "releaseResource");
        });
        context.abort(null);
        assertThat(output.getAll())
            .contains("agent.preparation.cleanup.failed executionId=cancel-resource", "releaseResource")
            .doesNotContain("private-");
    }

    @Test
    void startFailureStillAllowsCorrelatedCleanup(CapturedOutput output) {
        var failing = new AgentLifecycleScope<String>(() -> new AgentExecutionLifecycle<>() {
            public void onStart(AgentRequestContext context) {
                throw failure("start", "startAction");
            }

            public void close() {
                throw failure("close", "lateClose");
            }
        });
        assertThatThrownBy(() -> failing.start(context("start-resource"))).isInstanceOf(IllegalStateException.class);
        failing.cancel();
        assertThat(output.getAll()).contains("agent.lifecycle.cancel.failed executionId=start-resource", "lateClose");
    }

    @Test
    void deepCauseChainsStopAtTheDocumentedLimitAndMissingFilesStayReadable(CapturedOutput output) {
        var error = failure("last", "hiddenLastCause");
        for (int index = 0; index < 12; index++) {
            var wrapper = new IllegalArgumentException("private-wrapper", error);
            wrapper.setStackTrace(
                    new StackTraceElement[] { new StackTraceElement("Wrapper", "invoke" + index, null, -1) });
            error = new IllegalStateException("private-layer", wrapper);
            error.setStackTrace(new StackTraceElement[0]);
        }
        new AgentExecution("sync", ObservationRegistry.NOOP, null).failed(error, new EvidenceTrace());
        assertThat(output.getAll()).contains("unknown:-1", "errors truncated")
            .doesNotContain("hiddenLastCause", "private-");
    }

    @Test
    void failuresShowCauseAndSuppressedFramesWithoutMessages(CapturedOutput output) {
        var cause = failure("cause", "businessLookup");
        var error = new IllegalArgumentException("private-wrapper", cause);
        error.setStackTrace(new StackTraceElement[] { new StackTraceElement("Application", "invoke", "App.java", 10) });
        error.addSuppressed(failure("cleanup", "releaseConnection"));
        new AgentExecution("sync", ObservationRegistry.NOOP, null).failed(error, new EvidenceTrace());
        assertThat(output.getAll())
            .contains("Application.invoke", "businessLookup", "releaseConnection", "suppressed", "cause")
            .doesNotContain("private-");
    }

    @Test
    void toolBudgetFailureHasAnExplicitReasonInsteadOfDependingOnItsMessage(CapturedOutput output) {
        var context = context("budget");
        context.govern(null, Duration.ofSeconds(5), new AgentExecutionLimits(1, 1, 1));
        context.beforeTool();
        var error = catchThrowable(context::beforeTool);
        assertThat(error).isInstanceOf(IllegalStateException.class).hasMessage("shared tool budget exhausted");
        new AgentExecution("sync", ObservationRegistry.NOOP, null).failed(error, new EvidenceTrace());
        assertThat(output.getAll()).contains("reason=TOOL_BUDGET_EXHAUSTED");
    }

    @Test
    void diagnosticTraversalIsBoundedHandlesCyclesAndNeverCallsThrowableToString(CapturedOutput output) {
        var first = failure("first", "firstFrame");
        var second = failure("second", "secondFrame");
        first.initCause(second);
        second.initCause(first);
        var error = new IllegalArgumentException("private-root", first) {
            public String toString() {
                throw new AssertionError("must not render throwable");
            }
        };
        var frames = new StackTraceElement[20];
        for (int index = 0; index < frames.length; index++) {
            frames[index] = new StackTraceElement("Application", "frame" + index, "App.java", index);
        }
        error.setStackTrace(frames);
        for (int index = 0; index < 20; index++) {
            error.addSuppressed(failure("suppressed", "suppressed" + index));
        }
        assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> new AgentExecution("sync", ObservationRegistry.NOOP, null).failed(error, new EvidenceTrace()));
        assertThat(output.getAll()).contains("frame5(", "framesTruncated", "cycle/reference", "truncated")
            .doesNotContain("frame6(", "suppressed19(", "private-");
        assertThat(output.getAll().length()).isLessThan(10000);
    }

    @Test
    void diagnosticLocationsAreSingleLineEvenForUnusualStackMetadata(CapturedOutput output) {
        var error = failure("stack", "unused");
        error.setStackTrace(new StackTraceElement[] {
                new StackTraceElement("Service\nforged", "lookup\r\nentry", "x".repeat(1000) + "\u2028.java", 10) });
        new AgentExecution("sync", ObservationRegistry.NOOP, null).failed(error, new EvidenceTrace());
        assertThat(output.getAll()).contains("Service_forged.lookup__entry")
            .doesNotContain("Service\nforged", "\u2028", "x".repeat(129), "private-");
        assertThat(output.getAll().lines().filter(line -> line.contains("agent.execution.end"))).hasSize(1);
    }

    @Test
    void diagnosticOutputIncludesExactlyEightErrorsAndSixFramesAtTheBoundary(CapturedOutput output) {
        Throwable error = null;
        for (int index = 8; index >= 0; index--) {
            var next = new IllegalStateException("private-" + index, error);
            var frames = new StackTraceElement[6];
            for (int frame = 0; frame < frames.length; frame++) {
                frames[frame] = new StackTraceElement("Layer" + index, "frame" + frame, "Layer.java", frame);
            }
            next.setStackTrace(frames);
            error = next;
        }
        new AgentExecution("sync", ObservationRegistry.NOOP, null).failed(error, new EvidenceTrace());
        assertThat(output.getAll()).contains("errorAt=Layer7.frame0", "Layer7.frame5", "errors truncated")
            .doesNotContain("Layer8.", "framesTruncated", "private-");
        assertThat(java.util.regex.Pattern.compile("\\[error(?:\\.cause)* type=")
            .matcher(output.getAll())
            .results()
            .count()).isEqualTo(8);
    }

    @Test
    void truncatedSuppressedGroupsAreDistinguishedFromGroupsThatFit(CapturedOutput output) {
        var cause = failure("cause", "nestedCause");
        var error = new IllegalArgumentException("private-wrapper", cause);
        for (int index = 0; index < 8; index++) {
            error.addSuppressed(failure("cleanup", "release" + index));
        }
        new AgentExecution("sync", ObservationRegistry.NOOP, null).failed(error, new EvidenceTrace());
        assertThat(output.getAll()).contains("suppressed truncated");
    }

    @Test
    void exactlyFittingSuppressedGroupDoesNotClaimQueueTruncation(CapturedOutput output) {
        var error = failure("root", "lookup");
        for (int index = 0; index < 8; index++) {
            error.addSuppressed(failure("cleanup", "release" + index));
        }
        new AgentExecution("sync", ObservationRegistry.NOOP, null).failed(error, new EvidenceTrace());
        assertThat(output.getAll()).contains("errors truncated").doesNotContain("suppressed truncated");
    }

    @ParameterizedTest
    @ValueSource(strings = { "tool", "child", "depth", "round" })
    void scopeLimitReasonsAreRecordedWithoutMessageParsing(String limit, CapturedOutput output) {
        try (var scope = new AgentExecutionScope(Duration.ofSeconds(5), new AgentExecutionLimits(1, 0, 1), 1)) {
            Runnable invocation = switch (limit) {
                case "tool" -> {
                    scope.beforeTool();
                    yield scope::beforeTool;
                }
                case "child" -> () -> scope.beforeChild(0);
                case "depth" -> () -> scope.beforeChild(1);
                case "round" -> {
                    scope.enter().run();
                    yield scope::enter;
                }
                default -> throw new AssertionError(limit);
            };
            var error = catchThrowable(invocation::run);
            assertThat(error).isInstanceOf(IllegalStateException.class);
            new AgentExecution("sync", ObservationRegistry.NOOP, null).failed(error, new EvidenceTrace());
            String reason = switch (limit) {
                case "tool" -> "SCOPE_TOOL_BUDGET_EXHAUSTED";
                case "child" -> "SCOPE_CHILD_BUDGET_EXHAUSTED";
                case "depth" -> "SCOPE_DEPTH_EXHAUSTED";
                case "round" -> "SCOPE_ROUND_BUDGET_EXHAUSTED";
                default -> throw new AssertionError(limit);
            };
            assertThat(output.getAll()).contains("reason=" + reason);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1 })
    void childCallLimitsHaveDistinctReasons(int depth, CapturedOutput output) {
        var tool = mock(AgentDelegationTool.class);
        when(tool.targetAgentId()).thenReturn("child");
        when(tool.getToolDefinition()).thenReturn(org.springframework.ai.tool.definition.ToolDefinition.builder()
            .name("delegate")
            .description("delegate")
            .inputSchema("{}")
            .build());
        var context = new AgentRequestContext("parent", ignored -> List.of(tool), new ObjectMapper());
        context.govern(null, Duration.ofSeconds(5), new AgentExecutionLimits(1, 0, depth));
        context.selectTools(new AgentToolRequest("question", java.util.Map.of()));
        var error = catchThrowable(() -> context.callAgent(AgentRequest.builder("question").agentId("child").build()));
        assertThat(error).isInstanceOf(IllegalStateException.class);
        new AgentExecution("sync", ObservationRegistry.NOOP, null).failed(error, new EvidenceTrace());
        assertThat(output.getAll())
            .contains("reason=" + (depth == 0 ? "DELEGATION_DEPTH_EXHAUSTED" : "CHILD_BUDGET_EXHAUSTED"));
    }

    private AgentRequestContext context(String id) {
        return new AgentRequestContext(id, ignored -> List.of(), new ObjectMapper());
    }

    private IllegalStateException failure(String message, String method) {
        var error = new IllegalStateException("private-" + message);
        error.setStackTrace(
                new StackTraceElement[] { new StackTraceElement("BusinessService", method, "Business.java", 42) });
        return error;
    }

}
