package quick.start.boot.mdsassistant;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

final class MicrometerMdsQueryMetrics implements MdsQueryMetrics {

    private static final Set<String> KNOWN_CAPABILITIES = buildKnownCapabilities();

    private final MeterRegistry registry;

    MicrometerMdsQueryMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    private static Set<String> buildKnownCapabilities() {
        var ids = new HashSet<>(MdsCapabilityCatalog.KNOWN_BUSINESS_CAPABILITY_IDS);
        ids.add("assistant.capabilities");
        ids.add(MdsBusinessQuery.KNOWLEDGE_QA_CAPABILITY);
        return Set.copyOf(ids);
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
        if (MdsKnowledgeQa.SOURCE_NAME.equals(source)) {
            return "knowledge";
        }
        if (source.contains("SvcRelatedObject")) {
            return "related";
        }
        if (source.contains("/api/CN/") || source.contains("change-notice")) {
            return "cn";
        }
        if (source.contains("/api/PR03/")) {
            return "product";
        }
        if (source.contains("/api/EQ10/") || source.contains("recipe")) {
            return "lrcp";
        }
        if (source.contains("/api/EQ12/") || source.contains("/api/EQ13/") || source.contains("/api/EQ14/")
                || source.contains("edc")) {
            return "edc";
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
