package quick.start.boot.mdsassistant;

import java.util.Set;
import java.util.concurrent.TimeUnit;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

final class MicrometerMdsQueryMetrics implements MdsQueryMetrics {

    private static final Set<String> KNOWN_CAPABILITIES = Set.of(MdsCapabilityCatalog.LATEST_FLOW,
            MdsCapabilityCatalog.FLOW_DETAIL, MdsCapabilityCatalog.FLOW_VERSIONS, MdsCapabilityCatalog.FLOW_DEPLOYMENT,
            MdsCapabilityCatalog.FLOW_STEP_OVERVIEW, MdsCapabilityCatalog.EQUIPMENT_MASTER,
            MdsCapabilityCatalog.EQUIPMENT_LIST, MdsCapabilityCatalog.STEP_MASTER, MdsCapabilityCatalog.CPO_FLOW_DETAIL,
            MdsCapabilityCatalog.CPO_OPERATION_OVERVIEW, "assistant.capabilities");

    private final MeterRegistry registry;

    MicrometerMdsQueryMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void record(String capability, MdsBusinessQuery.Intent intent, String source, MdsQueryAudit.Outcome outcome,
            long durationMs, Integer resultCount) {
        String safeCapability = KNOWN_CAPABILITIES.contains(capability) ? capability : "unknown";
        String safeIntent = intent == null ? "unknown" : intent.name().toLowerCase(java.util.Locale.ROOT);
        String safeSourceGroup = sourceGroup(source);
        String safeOutcome = outcome.name().toLowerCase(java.util.Locale.ROOT);
        var tags = io.micrometer.core.instrument.Tags.of("capability", safeCapability, "intent", safeIntent,
                "source_group", safeSourceGroup, "outcome", safeOutcome);
        registry.counter("mds.assistant.queries", tags).increment();
        Timer.builder("mds.assistant.query.duration")
            .tags(tags)
            .register(registry)
            .record(durationMs, TimeUnit.MILLISECONDS);
        if (resultCount != null) {
            registry.summary("mds.assistant.query.results", tags).record(resultCount);
        }
    }

    private static String sourceGroup(String source) {
        if (source == null || source.isBlank()) {
            return "unknown";
        }
        if (source.contains(" + ")) {
            return "composite";
        }
        if (source.contains("cpo")) {
            return "cpo";
        }
        if (source.contains("step")) {
            return "step";
        }
        if (source.contains("eqp") || source.contains("EQ01")) {
            return "equipment";
        }
        if (source.contains("flow")) {
            return "flow";
        }
        return "unknown";
    }

}
