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

    @Test
    void recognizesAllExpandedCapabilitiesAndSourceGroups() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMdsQueryMetrics(registry);

        metrics.record(MdsCapabilityCatalog.CN_OVERVIEW, MdsBusinessQuery.Intent.BUSINESS_QUERY,
                "/utility/change-notice/searchList", MdsQueryAudit.Outcome.SUCCEEDED, 20, 1);
        metrics.record(MdsCapabilityCatalog.OBJECT_RELATED, MdsBusinessQuery.Intent.BUSINESS_QUERY,
                "/api/EQ11/SvcRelatedObject", MdsQueryAudit.Outcome.SUCCEEDED, 25, 1);
        metrics.record(MdsCapabilityCatalog.PRODUCT_MASTER, MdsBusinessQuery.Intent.BUSINESS_QUERY,
                "/api/PR03/SvcGetObjectInfo", MdsQueryAudit.Outcome.SUCCEEDED, 30, 1);
        metrics.record(MdsCapabilityCatalog.LRCP_DETAIL, MdsBusinessQuery.Intent.BUSINESS_QUERY,
                "/api/EQ10/SvcGetObjectInfo", MdsQueryAudit.Outcome.SUCCEEDED, 35, 1);
        metrics.record(MdsCapabilityCatalog.EDC_PLAN_DETAIL, MdsBusinessQuery.Intent.BUSINESS_QUERY,
                "/api/EQ12/SvcGetObjectInfo", MdsQueryAudit.Outcome.SUCCEEDED, 40, 1);
        metrics.record(MdsCapabilityCatalog.EDC_PLAN_FORMULA_OVERVIEW, MdsBusinessQuery.Intent.BUSINESS_QUERY,
                "/api/EQ12/SvcGetObjectInfo + /api/EQ14/SvcSearchObjectInfo", MdsQueryAudit.Outcome.SUCCEEDED, 45, 1);

        assertThat(registry.get("mds.assistant.queries")
            .tag("capability", "cn.overview")
            .tag("source_group", "cn")
            .counter()
            .count()).isEqualTo(1);
        assertThat(registry.get("mds.assistant.queries")
            .tag("capability", "object.related")
            .tag("source_group", "related")
            .counter()
            .count()).isEqualTo(1);
        assertThat(registry.get("mds.assistant.queries")
            .tag("capability", "product.master")
            .tag("source_group", "product")
            .counter()
            .count()).isEqualTo(1);
        assertThat(registry.get("mds.assistant.queries")
            .tag("capability", "lrcp.detail")
            .tag("source_group", "lrcp")
            .counter()
            .count()).isEqualTo(1);
        assertThat(registry.get("mds.assistant.queries")
            .tag("capability", "edc.plan.detail")
            .tag("source_group", "edc")
            .counter()
            .count()).isEqualTo(1);
        assertThat(registry.get("mds.assistant.queries")
            .tag("capability", "edc.plan.formula.overview")
            .tag("source_group", "composite")
            .counter()
            .count()).isEqualTo(1);
    }

}
