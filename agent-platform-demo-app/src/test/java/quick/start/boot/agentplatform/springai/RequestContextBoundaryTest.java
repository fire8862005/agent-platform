package quick.start.boot.agentplatform.springai;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class RequestContextBoundaryTest {

    private AgentRequestContext context(AgentToolResolver resolver) {
        return new AgentRequestContext("boundary", resolver, new ObjectMapper());
    }

    @Test
    void answerOverrideAndStreamBlockExposeTheirExactIndependentStates() {
        var context = context(ignored -> List.of());
        assertThat(context.isBlocked()).isFalse();
        assertThat(context.isStreamBlocked()).isFalse();
        var answer = new AgentClient.Answer("answer", AnswerEvidenceStatus.NO_SOURCE, "", List.of(), "boundary");
        context.setAnswerOverride(answer);
        assertThat(context.answerOverride()).isSameAs(answer);
        assertThat(context.isBlocked()).isFalse();
        context.setAnswerOverride(
                new AgentClient.Answer("blocked", AnswerEvidenceStatus.BLOCKED, "", List.of(), "boundary"));
        assertThat(context.isBlocked()).isTrue();
        assertThat(context.isStreamBlocked()).isFalse();
        context.blockStream();
        assertThat(context.isStreamBlocked()).isTrue();
        context.setAnswerOverride(answer);
        assertThat(context.isBlocked()).isTrue();
    }

    @Test
    void exactToolBudgetIsAvailableAndChildrenCannotOutliveTheirParent() {
        var parent = context(ignored -> List.of());
        parent.govern(null, Duration.ofSeconds(5), new AgentExecutionLimits(1, 1, 1));
        var child = context(ignored -> List.of());
        child.govern(parent, Duration.ofSeconds(50), AgentExecutionLimits.DEFAULT);
        assertThat(child.inactive()).isFalse();
        child.beforeTool();
        assertThatIllegalStateException().isThrownBy(parent::beforeTool).withMessage("shared tool budget exhausted");
        parent.end();
        assertThat(child.inactive()).isTrue();
        assertThatThrownBy(child::ensureActive).isInstanceOf(CancellationException.class);
        assertThat(parent.termination().thenReturn("ended").block(Duration.ofSeconds(1))).isEqualTo("ended");
    }

    @Test
    void elapsedDeadlinesReportZeroRemainingAndInactive() {
        var context = context(ignored -> List.of());
        context.govern(null, Duration.ZERO, AgentExecutionLimits.DEFAULT);
        assertThat(context.remaining()).isEqualTo(Duration.ZERO);
        assertThat(context.inactive()).isTrue();
        assertThatThrownBy(context::ensureActive).hasRootCauseInstanceOf(java.util.concurrent.TimeoutException.class);
    }

    @Test
    void abortNotifiesAndPreservesPrimaryAndCleanupFailures() {
        var context = context(ignored -> List.of());
        var notices = new AtomicInteger();
        var primary = new IllegalStateException("primary");
        var cleanup = new IllegalArgumentException("cleanup");
        context.preparation().onTermination(notices::incrementAndGet);
        context.preparation().register(() -> {
            throw cleanup;
        });
        context.abort(primary);
        assertThat(primary.getSuppressed()).containsExactly(cleanup);
        assertThat(notices).hasValue(1);
        assertThat(context.inactive()).isTrue();
        context.abort(primary);
        assertThat(notices).hasValue(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void abortWithoutADistinctPrimaryNeverThrowsOrSelfSuppresses(boolean samePrimary, CapturedOutput output) {
        var context = context(ignored -> List.of());
        var cleanup = new IllegalStateException("private-cleanup");
        context.preparation().register(() -> {
            throw cleanup;
        });
        assertThatCode(() -> context.abort(samePrimary ? cleanup : null)).doesNotThrowAnyException();
        assertThat(cleanup.getSuppressed()).isEmpty();
        assertThat(output.getOut())
            .contains("agent.preparation.cleanup.failed executionId=" + context.executionId(),
                    "errorType=java.lang.IllegalStateException")
            .doesNotContain("private-cleanup");
    }

    @Test
    void successfulResourceCompletionDoesNotSendAbnormalNotifications() {
        var context = context(ignored -> List.of());
        var notices = new AtomicInteger();
        var closes = new AtomicInteger();
        context.preparation().onTermination(notices::incrementAndGet);
        context.preparation().register(closes::incrementAndGet);
        context.completeResources();
        assertThat(closes).hasValue(1);
        assertThat(notices).hasValue(0);
    }

    @Test
    void anInactiveExecutionStillPropagatesAnUnrelatedBusinessFailure() {
        var properties = new quick.start.boot.agentplatform.springai.config.AgentProperties(100, 100, "",
                Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                io.micrometer.observation.ObservationRegistry.NOOP);
        // 确定性重现终止标记与业务抛错的竞态，不依赖调度器时序。
        assertThatThrownBy(() -> executor.call(context -> {
            context.end();
            throw new IllegalStateException("business-failure");
        })).isInstanceOf(AgentExecutionException.class).hasRootCauseMessage("business-failure");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = { " " })
    void childCallsRejectMissingAgentIdentifiers(String id) {
        var context = context(ignored -> List.of());
        assertThatThrownBy(() -> context.callAgent(AgentRequest.builder("question").agentId(id).build()))
            .isInstanceOf(AgentRequestValidationException.class);
    }

    @Test
    void invalidToolsFailAtTheResolverBoundaryAndSelectionDurationsRemainBounded(CapturedOutput output) {
        var noDefinition = mock(ToolCallback.class);
        var blankDefinition = mock(ToolDefinition.class);
        when(blankDefinition.name()).thenReturn(" ");
        var blankName = mock(ToolCallback.class);
        when(blankName.getToolDefinition()).thenReturn(blankDefinition);
        for (var tools : List.of(Arrays.<ToolCallback>asList((ToolCallback) null), List.of(noDefinition),
                List.of(blankName))) {
            assertThatIllegalArgumentException()
                .isThrownBy(() -> context(ignored -> tools).selectTools(new AgentToolRequest("question", Map.of())));
        }
        context(ignored -> List.of()).selectTools(new AgentToolRequest("question", Map.of()));
        var durations = Pattern.compile("durationMs=(\\d+)")
            .matcher(output.getOut())
            .results()
            .map(match -> Long.parseLong(match.group(1)))
            .toList();
        assertThat(durations).hasSize(4).allSatisfy(duration -> assertThat(duration).isBetween(0L, 10000L));
    }

    @Test
    void nullJsonArgumentsAreRecordedAsEmptyAndToolDurationIsElapsedTime() {
        var tool = mock(ToolCallback.class);
        when(tool.getToolDefinition())
            .thenReturn(ToolDefinition.builder().name("query").description("query").inputSchema("{}").build());
        when(tool.call("null")).thenReturn("null");
        var context = context(ignored -> List.of());
        assertThat(context.wrap(tool).call("null")).isEqualTo("null");
        assertThat(context.evidence()).singleElement().satisfies(record -> {
            var evidence = (quick.start.boot.agentplatform.core.ToolEvidence) record;
            assertThat(evidence.arguments()).isEmpty();
            assertThat(evidence.result()).isNull();
            assertThat(evidence.durationMs()).isBetween(0L, 10000L);
        });
    }

}
