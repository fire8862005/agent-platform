package quick.start.boot.agentplatform.springai;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/** Micrometer 适配；未知 token 只增加 unknown 计数，不推算数量或费用。 */
public final class MicrometerAgentExecutionMetrics implements AgentExecutionMetrics {

    private final MeterRegistry registry;

    public MicrometerAgentExecutionMetrics(MeterRegistry registry) {
        this.registry = java.util.Objects.requireNonNull(registry, "registry");
    }

    @Override
    public void record(Measurement measurement) {
        var tags = io.micrometer.core.instrument.Tags.of("agent", tag(measurement.metadata().agentId()), "mode",
                tag(measurement.mode()), "outcome", measurement.outcome().name());
        Counter.builder("agent.execution.total").tags(tags).register(registry).increment();
        Timer.builder("agent.execution.duration")
            .tags(tags)
            .register(registry)
            .record(measurement.durationMs(), java.util.concurrent.TimeUnit.MILLISECONDS);
        Counter.builder("agent.tool.calls").tags(tags).register(registry).increment(measurement.toolCallCount());
        var usage = measurement.usage();
        if (!usage.known()) {
            Counter.builder("agent.tokens.unknown").tags(tags).register(registry).increment();
            return;
        }
        var tokenTags = tags.and("model", tag(usage.model()));
        add("input", usage.inputTokens(), tokenTags);
        add("output", usage.outputTokens(), tokenTags);
        add("total", usage.totalTokens(), tokenTags);
    }

    private void add(String kind, Integer value, io.micrometer.core.instrument.Tags tags) {
        if (value != null) {
            Counter.builder("agent.tokens").tags(tags.and("kind", kind)).register(registry).increment(value);
        }
    }

    private static String tag(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        return value.length() <= 64 ? value : value.substring(0, 64);
    }

}
