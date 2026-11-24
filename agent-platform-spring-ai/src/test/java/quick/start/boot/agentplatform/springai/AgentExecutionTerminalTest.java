package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.core.AgentExecutionEvent;
import quick.start.boot.agentplatform.core.EvidenceTrace;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class AgentExecutionTerminalTest {

    @Test
    void lateTerminalSignalsCannotRewriteTheFirstMetricOrPublishAnotherTerminal(CapturedOutput output) {
        var registry = ObservationRegistry.create();
        var meters = new SimpleMeterRegistry();
        registry.observationConfig().observationHandler(new DefaultMeterObservationHandler(meters));
        List<AgentExecutionEvent> events = new CopyOnWriteArrayList<>();
        var execution = new AgentExecution("sync", registry, null, ExecutionMetadata.empty(), events::add);
        execution.completed(false, new EvidenceTrace());
        execution.failed(new IllegalStateException("late"), new EvidenceTrace());
        execution.cancelled(new EvidenceTrace());

        assertThat(events).extracting(Object::getClass)
            .containsExactly(AgentExecutionEvent.Started.class, AgentExecutionEvent.Completed.class);
        assertThat(execution.observation().getContext().getLowCardinalityKeyValue("outcome").getValue())
            .isEqualTo("succeeded");
        assertThat(meters.get("agent.execution").timer().count()).isEqualTo(1);
        assertThat(output.getOut()
            .lines()
            .filter(line -> line.contains("agent.execution.end executionId=" + execution.id()))).hasSize(1);
    }

    @Test
    void failureLogsUseTheFirstFrameAndHandleMissingFramesWithoutRevealingMessages(CapturedOutput output) {
        var frame = new StackTraceElement("BusinessService", "lookup", "BusinessService.java", 42);
        var error = new IllegalStateException("private-detail");
        error.setStackTrace(new StackTraceElement[] { frame });
        new AgentExecution("sync", ObservationRegistry.NOOP, null).failed(error, new EvidenceTrace());
        error.setStackTrace(new StackTraceElement[0]);
        new AgentExecution("sync", ObservationRegistry.NOOP, null).failed(error, new EvidenceTrace());

        assertThat(output.getOut())
            .contains("errorAt=BusinessService.lookup(BusinessService.java:42)", "errorAt=unknown")
            .doesNotContain("private-detail");
        var durations = Pattern.compile("durationMs=(\\d+)")
            .matcher(output.getOut())
            .results()
            .map(match -> Long.parseLong(match.group(1)))
            .toList();
        assertThat(durations).hasSize(2).allSatisfy(duration -> assertThat(duration).isBetween(0L, 10000L));
    }

}
