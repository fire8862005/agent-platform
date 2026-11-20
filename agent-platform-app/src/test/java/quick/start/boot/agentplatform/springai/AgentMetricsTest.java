package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.core.EvidenceTrace;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class AgentMetricsTest {

    @Test
    void allAgentExecutionOutcomesUseOneStableMetricTagSet() {
        var observations = ObservationRegistry.create();
        var meters = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        observations.observationConfig().observationHandler(new DefaultMeterObservationHandler(meters));

        new AgentExecution("sync", observations, null).completed(false, new EvidenceTrace());
        new AgentExecution("sync", observations, null).failed(new IllegalStateException("hidden"), new EvidenceTrace());
        new AgentExecution("stream", observations, null).cancelled(new EvidenceTrace());

        String scrape = meters.scrape();
        assertThat(scrape).contains("agent_execution_seconds_count");
        assertThat(scrape).contains("outcome=\"succeeded\"", "outcome=\"failed\"", "outcome=\"cancelled\"");
        assertThat(scrape).doesNotContain("meterRegistrationFailed", "hidden");
    }

}
