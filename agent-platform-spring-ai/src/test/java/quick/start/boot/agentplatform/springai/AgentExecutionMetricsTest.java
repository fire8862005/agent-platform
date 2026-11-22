package quick.start.boot.agentplatform.springai;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentExecutionMetricsTest {

    @Test
    void recordsDurationOutcomeToolCallsAndKnownTokenCounts() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerAgentExecutionMetrics(registry);
        metrics.record(new AgentExecutionMetrics.Measurement("execution",
                new ExecutionMetadata("planner", null, null, null, null), "sync",
                AgentExecutionMetrics.Outcome.SUCCEEDED, 42, 3,
                new AgentExecutionMetrics.Usage("qwen3:1.7b", 11, 4, 15)));

        assertThat(registry.get("agent.execution.total").counter().count()).isEqualTo(1);
        assertThat(
                registry.get("agent.execution.duration").timer().totalTime(java.util.concurrent.TimeUnit.MILLISECONDS))
            .isEqualTo(42);
        assertThat(registry.get("agent.tool.calls").counter().count()).isEqualTo(3);
        assertThat(registry.get("agent.tokens").tag("kind", "input").counter().count()).isEqualTo(11);
        assertThat(registry.get("agent.tokens").tag("kind", "output").counter().count()).isEqualTo(4);
        assertThat(registry.get("agent.tokens").tag("kind", "total").counter().count()).isEqualTo(15);
    }

    @Test
    void recordsUnknownUsageWithoutEstimatingTokens() {
        var registry = new SimpleMeterRegistry();
        new MicrometerAgentExecutionMetrics(registry).record(new AgentExecutionMetrics.Measurement("execution",
                ExecutionMetadata.empty(), "stream", AgentExecutionMetrics.Outcome.FAILED, 1, 0,
                new AgentExecutionMetrics.Usage("unknown", null, null, null)));

        assertThat(registry.get("agent.tokens.unknown").counter().count()).isEqualTo(1);
        assertThat(registry.find("agent.tokens").counters()).isEmpty();
    }

    @Test
    void rejectsNegativeMeasurements() {
        assertThatThrownBy(() -> new AgentExecutionMetrics.Usage("model", -1, null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AgentExecutionMetrics.Measurement("id", ExecutionMetadata.empty(), "sync",
                AgentExecutionMetrics.Outcome.SUCCEEDED, -1, 0,
                new AgentExecutionMetrics.Usage("unknown", null, null, null)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void executorPublishesProviderUsageAtTheFrameworkBoundary() {
        var measurements = new CopyOnWriteArrayList<AgentExecutionMetrics.Measurement>();
        var calls = new AtomicInteger();
        var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP, quick.start.boot.agentplatform.core.ExecutionEventSink.NOOP,
                AgentExecutionLimits.DEFAULT, ToolResultPolicy.DEFAULT, measurements::add);
        var model = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                calls.incrementAndGet();
                return new ChatResponse(List.of(new Generation(new AssistantMessage("{\"value\":\"ok\"}"))),
                        ChatResponseMetadata.builder().model("test-model").usage(new DefaultUsage(3, 2, 5)).build());
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.empty();
            }
        };
        var agent = new AgentClientFactory(executor, properties)
            .create(AgentDefinition.builder("usage-agent", ChatClient.builder(model).build()).build());

        assertThat(agent.entity(AgentRequest.of("entity"), Entity.class).value()).isEqualTo("ok");
        assertThat(calls).hasValue(1);

        assertThat(measurements).singleElement().satisfies(measurement -> {
            assertThat(measurement.metadata().agentId()).isEqualTo("usage-agent");
            assertThat(measurement.outcome()).isEqualTo(AgentExecutionMetrics.Outcome.SUCCEEDED);
            assertThat(measurement.usage().model()).isEqualTo("test-model");
            assertThat(measurement.usage().totalTokens()).isEqualTo(5);
        });
    }

    record Entity(String value) {
    }

}
