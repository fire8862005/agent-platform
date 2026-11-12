package quick.start.boot.agentplatform.state;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import quick.start.boot.agentplatform.springai.tool.GuardedToolCallback;
import static org.assertj.core.api.Assertions.*;

class GuardedToolCallbackTest {

    private final AtomicInteger calls = new AtomicInteger();

    @Test
    void rejectsUnauthorizedAndOversizedInputBeforeAnySideEffects() {
        var guarded = guarded("ok", (input, context) -> {
            if (!Boolean.TRUE.equals(context.getContext().get("allowed")))
                throw new SecurityException("not authorized");
        }, java.util.function.UnaryOperator.identity());
        assertThatThrownBy(() -> guarded.call("{}", new ToolContext(Map.of()))).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> guarded.call("x".repeat(11), new ToolContext(Map.of("allowed", true))))
            .hasMessageContaining("tool input");
        assertThatThrownBy(() -> guarded.call(null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(calls).hasValue(0);
        assertThat(guarded.call("x".repeat(10), new ToolContext(Map.of("allowed", true)))).isEqualTo("ok");
        assertThat(calls).hasValue(1);
    }

    @Test
    void projectsSensitiveResultsAndRejectsOversizedResultsWithoutRetrying() {
        var guarded = guarded("secret", (input, context) -> {
        }, raw -> "masked");
        assertThat(guarded.call("{}")).isEqualTo("masked");
        var large = guarded("x".repeat(21), (input, context) -> {
        }, raw -> "small");
        assertThatThrownBy(() -> large.call("{}")).hasMessageContaining("tool output");
        var expanding = guarded("ok", (input, context) -> {
        }, raw -> "x".repeat(21));
        assertThatThrownBy(() -> expanding.call("{}")).hasMessageContaining("tool output");
        assertThat(calls).hasValue(3);
    }

    @Test
    void keepsNativeMetadataAndAcceptsExactResultLimit() {
        var guarded = guarded("x".repeat(20), (input, context) -> {
        }, java.util.function.UnaryOperator.identity());
        assertThat(guarded.call("{}")).hasSize(20);
        assertThat(guarded.getToolDefinition().name()).isEqualTo("lookup");
        assertThatThrownBy(() -> new GuardedToolCallback.Limits(0, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GuardedToolCallback.Limits(1, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    private GuardedToolCallback guarded(String output, java.util.function.BiConsumer<String, ToolContext> authorize,
            java.util.function.UnaryOperator<String> projection) {
        ToolCallback tool = new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("lookup").description("Read").inputSchema("{}").build();
            }

            public String call(String input) {
                calls.incrementAndGet();
                return output;
            }
        };
        return new GuardedToolCallback(tool,
                new GuardedToolCallback.Policy(new GuardedToolCallback.Limits(10, 20), authorize, projection));
    }

}
