package quick.start.boot.mdsassistant;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

final class MicrometerMdsQueryMetrics implements MdsQueryMetrics {

    private final MeterRegistry registry;

    private final Set<String> knownCapabilities;

    MicrometerMdsQueryMetrics(MeterRegistry registry, Set<String> businessCapabilityIds) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.knownCapabilities = buildKnownCapabilities(
                Objects.requireNonNull(businessCapabilityIds, "businessCapabilityIds"));
    }

    private static Set<String> buildKnownCapabilities(Set<String> businessCapabilityIds) {
        var ids = new HashSet<>(businessCapabilityIds);
        ids.add("assistant.capabilities");
        ids.add(MdsBusinessQuery.KNOWLEDGE_QA_CAPABILITY);
        return Set.copyOf(ids);
    }

    @Override
    public void record(String capability, MdsBusinessQuery.Intent intent, String source, MdsQueryAudit.Outcome outcome,
            long durationMs, Integer resultCount) {
        String safeCapability = capability != null && knownCapabilities.contains(capability) ? capability : "unknown";
        String safeIntent = intent == null ? "unknown" : intent.name().toLowerCase(java.util.Locale.ROOT);
        String safeSourceGroup = sourceGroup(source);
        String safeOutcome = outcome == null ? "unknown" : outcome.name().toLowerCase(java.util.Locale.ROOT);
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
        var fixedGroup = java.util.Map
            .of(MdsKnowledgeQa.SOURCE_NAME, "knowledge", MdsQueries.ROUTE_SOURCE, "route", MdsQueries.RECIPE_SOURCE,
                    "recipe")
            .get(source);
        if (fixedGroup != null) {
            return fixedGroup;
        }
        if (source.contains("SvcRelatedObject")) {
            return "related";
        }
        String domainGroup = domainSourceGroup(source);
        return domainGroup == null ? utilitySourceGroup(source) : domainGroup;
    }

    private static String domainSourceGroup(String source) {
        if (source.contains("/api/CN/") || source.contains("change-notice")) {
            return "cn";
        }
        if (source.contains("/api/PR03/")) {
            return "product";
        }
        if (source.contains("/api/EQ10/") || source.contains("recipe")) {
            return "lrcp";
        }
        if (isEdcSource(source)) {
            return "edc";
        }
        return null;
    }

    private static boolean isEdcSource(String source) {
        return source.contains("/api/EQ12/") || source.contains("/api/EQ13/") || source.contains("/api/EQ14/")
                || source.contains("edc");
    }

    private static String utilitySourceGroup(String source) {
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
