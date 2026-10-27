package com.example.agentplatform.springai;

import com.example.agentplatform.core.EvidenceTrace;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class AgentMetricsTest {

    @Test
    void allAgentExecutionOutcomesUseOneStableMetricTagSet() {
        var observations = ObservationRegistry.create();
        var meters = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        observations.observationConfig().observationHandler(new DefaultMeterObservationHandler(meters));

        new AgentExecution("sync", observations, null).completed(answer(AnswerEvidenceStatus.TOOL_RESULT_AVAILABLE),
                new EvidenceTrace());
        new AgentExecution("sync", observations, null).failed(new IllegalStateException("hidden"), new EvidenceTrace());
        new AgentExecution("stream", observations, null).cancelled(new EvidenceTrace());

        String scrape = meters.scrape();
        assertThat(scrape).contains("agent_execution_seconds_count");
        assertThat(scrape).contains("outcome=\"succeeded\"", "outcome=\"failed\"", "outcome=\"cancelled\"");
        assertThat(scrape).doesNotContain("meterRegistrationFailed", "hidden");
    }

    private static AgentChatService.Answer answer(AnswerEvidenceStatus status) {
        return new AgentChatService.Answer("answer", status, "notice", List.of(), "execution");
    }

}
