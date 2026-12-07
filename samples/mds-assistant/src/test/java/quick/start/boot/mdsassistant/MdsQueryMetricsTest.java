package quick.start.boot.mdsassistant;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MdsQueryMetricsTest {

    private static final Set<String> ASSEMBLED_CAPABILITY_IDS = MdsCapabilityCatalog
        .assemble(new MdsQueries(RestClient.builder().baseUrl("http://mds.test").build()))
        .metadata()
        .capabilityIds();

    @Test
    void exportsPrometheusCounterWithBoundedLabels() {
        var registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        var metrics = new MicrometerMdsQueryMetrics(registry, ASSEMBLED_CAPABILITY_IDS);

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
        var metrics = new MicrometerMdsQueryMetrics(registry, ASSEMBLED_CAPABILITY_IDS);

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
        var metrics = new MicrometerMdsQueryMetrics(registry, ASSEMBLED_CAPABILITY_IDS);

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

    @Test
    void routeAndRecipeDetailsUseBoundedSpecificSourceGroups() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMdsQueryMetrics(registry, ASSEMBLED_CAPABILITY_IDS);
        for (var capability : java.util.List.of("route", "recipe")) {
            String source = capability.equals("route") ? MdsQueries.ROUTE_SOURCE : MdsQueries.RECIPE_SOURCE;
            metrics.record(capability + ".detail", MdsBusinessQuery.Intent.BUSINESS_QUERY, source,
                    MdsQueryAudit.Outcome.SUCCEEDED, 1, 1);
            assertThat(registry.get("mds.assistant.queries")
                .tag("capability", capability + ".detail")
                .tag("source_group", capability)
                .counter()
                .count()).isEqualTo(1);
        }
    }

    @Test
    void derivedCapabilityAllowlistIsImmutableFrozenAgainstCallerMutationAndTriggersZeroDownstreamHttpCalls() {
        var httpCalls = new AtomicInteger();
        var countingClient = RestClient.builder().requestFactory((uri, method) -> {
            httpCalls.incrementAndGet();
            throw new AssertionError("Metadata assembly and metrics recording must not call MDS HTTP: " + uri);
        }).baseUrl("http://mds.test").build();
        var metadata = MdsCapabilityCatalog.assemble(new MdsQueries(countingClient)).metadata();

        var capabilityIds = metadata.capabilityIds();
        var descriptionIds = metadata.descriptions()
            .stream()
            .map(BusinessQueryCatalog.CapabilityDescription::id)
            .collect(Collectors.toUnmodifiableSet());
        assertThat(capabilityIds).hasSize(41).isEqualTo(descriptionIds);
        assertThatThrownBy(() -> capabilityIds.add("forged.capability"))
            .isInstanceOf(UnsupportedOperationException.class);

        var mutableCallerSet = new HashSet<>(capabilityIds);
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMdsQueryMetrics(registry, mutableCallerSet);
        mutableCallerSet.clear();
        mutableCallerSet.add("forged.capability");

        for (String capabilityId : capabilityIds) {
            metrics.record(capabilityId, MdsBusinessQuery.Intent.BUSINESS_QUERY, "/api/EQ01/SvcGetObjectInfo",
                    MdsQueryAudit.Outcome.SUCCEEDED, 10, 1);
            assertThat(registry.get("mds.assistant.queries").tag("capability", capabilityId).counter().count())
                .isEqualTo(1);
        }
        metrics.record("assistant.capabilities", MdsBusinessQuery.Intent.CAPABILITY_DISCOVERY, "",
                MdsQueryAudit.Outcome.SUCCEEDED, 5, 21);
        metrics.record(MdsBusinessQuery.KNOWLEDGE_QA_CAPABILITY, MdsBusinessQuery.Intent.KNOWLEDGE_QA,
                MdsKnowledgeQa.SOURCE_NAME, MdsQueryAudit.Outcome.SUCCEEDED, 15, 2);
        metrics.record("forged.capability", MdsBusinessQuery.Intent.UNSUPPORTED, "/untrusted",
                MdsQueryAudit.Outcome.FAILED, 12, null);

        assertThat(registry.get("mds.assistant.queries").tag("capability", "assistant.capabilities").counter().count())
            .isEqualTo(1);
        assertThat(registry.get("mds.assistant.queries")
            .tag("capability", MdsBusinessQuery.KNOWLEDGE_QA_CAPABILITY)
            .counter()
            .count()).isEqualTo(1);
        assertThat(registry.get("mds.assistant.queries").tag("capability", "unknown").counter().count()).isEqualTo(1);
        assertThat(registry.find("mds.assistant.queries").tag("capability", "forged.capability").counter()).isNull();
        assertThat(httpCalls).hasValue(0);
    }

    @Test
    void nullCapabilityAndNullOutcomeCollapseToUnknownWithoutNullPointerException() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMdsQueryMetrics(registry, ASSEMBLED_CAPABILITY_IDS);

        // Mirrors MdsWeb.handlePlannerFailure when Ollama / planner is unreachable.
        metrics.record(null, null, null, MdsQueryAudit.Outcome.FAILED, 18, null);
        metrics.record(null, null, null, null, 7, null);

        assertThat(registry.get("mds.assistant.queries")
            .tag("capability", "unknown")
            .tag("intent", "unknown")
            .tag("source_group", "unknown")
            .tag("outcome", "failed")
            .counter()
            .count()).isEqualTo(1);
        assertThat(registry.get("mds.assistant.queries")
            .tag("capability", "unknown")
            .tag("intent", "unknown")
            .tag("source_group", "unknown")
            .tag("outcome", "unknown")
            .counter()
            .count()).isEqualTo(1);
    }

}
