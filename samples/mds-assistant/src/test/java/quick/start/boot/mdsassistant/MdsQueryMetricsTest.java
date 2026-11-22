package quick.start.boot.mdsassistant;

import java.util.concurrent.TimeUnit;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MdsQueryMetricsTest {

    @Test
    void exportsPrometheusCounterWithBoundedLabels() {
        var registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        var metrics = new MicrometerMdsQueryMetrics(registry);

        metrics.record(MdsCapabilityCatalog.FLOW_DETAIL, MdsBusinessQuery.Intent.BUSINESS_QUERY,
                "/utility/flow/searchFlowDetail", MdsQueryAudit.Outcome.SUCCEEDED, 85, 1);

        assertThat(registry.scrape()).contains("capability=\"flow.detail\"")
            .contains("intent=\"business_query\"")
            .contains("source_group=\"flow\"")
            .contains("outcome=\"succeeded\"");
    }

    @Test
    void recordsQueryCountDurationAndResultCountUsingBoundedTags() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMdsQueryMetrics(registry);

        metrics.record(MdsCapabilityCatalog.CPO_OPERATION_OVERVIEW, MdsBusinessQuery.Intent.BUSINESS_QUERY,
                "/utility/cpo-flow/searchDetail + /utility/flow/step/searchStepList", MdsQueryAudit.Outcome.SUCCEEDED,
                125, 4);
        metrics.record("planner-invented-capability-" + java.util.UUID.randomUUID(),
                MdsBusinessQuery.Intent.UNSUPPORTED, "/untrusted", MdsQueryAudit.Outcome.FAILED, 250, null);

        assertThat(registry.get("mds.assistant.queries")
            .tag("capability", "cpo.operation.overview")
            .tag("intent", "business_query")
            .tag("source_group", "composite")
            .tag("outcome", "succeeded")
            .counter()
            .count()).isEqualTo(1);
        assertThat(registry.get("mds.assistant.query.duration")
            .tag("capability", "cpo.operation.overview")
            .tag("intent", "business_query")
            .tag("source_group", "composite")
            .tag("outcome", "succeeded")
            .timer()
            .totalTime(TimeUnit.MILLISECONDS)).isEqualTo(125);
        assertThat(registry.get("mds.assistant.query.results")
            .tag("capability", "cpo.operation.overview")
            .tag("intent", "business_query")
            .tag("source_group", "composite")
            .tag("outcome", "succeeded")
            .summary()
            .totalAmount()).isEqualTo(4);
        assertThat(registry.get("mds.assistant.queries")
            .tag("capability", "unknown")
            .tag("intent", "unsupported")
            .tag("source_group", "unknown")
            .tag("outcome", "failed")
            .counter()
            .count()).isEqualTo(1);
        assertThat(registry.getMeters()).hasSize(5);
    }

}
