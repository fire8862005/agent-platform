package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.core.*;
import quick.start.boot.agentplatform.springai.EvidenceToolCallback;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class EvidenceToolCallbackTest {

    private final ToolCallback delegate = mock(ToolCallback.class);

    private EvidenceToolCallback callback(ToolCallback original, EvidenceTrace trace) {
        return new EvidenceToolCallback(original, trace, new ObjectMapper(), "test-execution");
    }

    @Test
    void nativeMetadataDefinitionContextAndResultArePreserved() {
        var definition = ToolDefinition.builder()
            .name("mcp.query")
            .description("原生描述")
            .inputSchema("{\"type\":\"object\"}")
            .build();
        var metadata = ToolMetadata.builder().returnDirect(true).build();
        when(delegate.getToolDefinition()).thenReturn(definition);
        when(delegate.getToolMetadata()).thenReturn(metadata);
        String original = "{ \"value\": 1 }";
        var upstream = new ToolContext(Map.of("upstream", "preserved"));
        when(delegate.call(anyString(), any(ToolContext.class))).thenAnswer(invocation -> {
            ToolContext context = invocation.getArgument(1);
            assertThat(context).isSameAs(upstream);
            return original;
        });
        var trace = new EvidenceTrace();
        var wrapper = callback(delegate, trace);
        assertThat(wrapper.getToolDefinition()).isSameAs(definition);
        assertThat(wrapper.getToolMetadata()).isSameAs(metadata);
        assertThat(wrapper.call("{\"userId\":\"admin\"}", upstream)).isEqualTo(original);
        assertThat(trace.toolEvidence()).singleElement().satisfies(e -> {
            assertThat(e.status()).isEqualTo(EvidenceRecord.Status.SUCCEEDED);
            assertThat(e.result()).isEqualTo(Map.of("value", 1));
        });
    }

    @Test
    void invalidArgumentsAreValidatedByTheNativeCallback() {
        var nativeCallback = ToolCallbacks.from(new AnnotatedTool())[0];
        var trace = new EvidenceTrace();
        assertThatThrownBy(() -> callback(nativeCallback, trace).call("[1,2]")).isInstanceOf(RuntimeException.class);
        assertThat(trace.toolEvidence().getFirst().status()).isEqualTo(EvidenceRecord.Status.FAILED);
    }

    @Test
    void businessRejectionIsPropagatedWithoutLeakingExceptionDetails() {
        when(delegate.getToolDefinition()).thenReturn(ToolDefinition.builder().name("business.private")
            .description("受限工具").inputSchema("{}").build());
        var rejection = new IllegalStateException("sensitive downstream details");
        when(delegate.call("{}")).thenThrow(rejection);
        var trace = new EvidenceTrace();
        assertThatThrownBy(() -> callback(delegate, trace).call("{}"))
            .isSameAs(rejection);
        verify(delegate).call("{}");
        assertThat(trace.toolEvidence().getFirst().status()).isEqualTo(EvidenceRecord.Status.FAILED);
        assertThat(trace.toolEvidence().getFirst().result()).isEqualTo(Map.of("error", "工具执行失败"));
    }

    @Test
    void nonJsonNativeOutputIsNotReencoded() {
        when(delegate.getToolDefinition()).thenReturn(ToolDefinition.builder().name("mcp.text")
            .description("文本工具").inputSchema("{}").build());
        when(delegate.call(anyString())).thenReturn("plain tool result");
        var trace = new EvidenceTrace();
        assertThat(callback(delegate, trace).call("{}")).isEqualTo("plain tool result");
        assertThat(trace.toolEvidence().getFirst().result()).isEqualTo("plain tool result");
    }

    @Test
    void springAiBuildsSchemaBindsArgumentsAndExcludesToolContext() throws Exception {
        ToolCallback nativeCallback = ToolCallbacks.from(new AnnotatedTool())[0];
        var schema = new ObjectMapper().readTree(nativeCallback.getToolDefinition().inputSchema());
        assertThat(schema.path("properties").has("customerId")).isTrue();
        assertThat(schema.path("properties").has("context")).isFalse();
        assertThat(schema.path("properties").path("customerId").path("description").asText()).isEqualTo("客户编号");
        var trace = new EvidenceTrace();
        assertThat(callback(nativeCallback, trace).call("{\"customerId\":\"C1001\"}",
                new ToolContext(Map.of("business-user", "U1"))))
            .contains("C1001");
        assertThat(trace.snapshot().getFirst().status()).isEqualTo(EvidenceRecord.Status.SUCCEEDED);
    }

    public static class AnnotatedTool {

        @Tool(name = "annotated.query", description = "从注解生成定义")
        public String query(@ToolParam(description = "客户编号") String customerId, ToolContext context) {
            assertThat(context.getContext()).containsEntry("business-user", "U1");
            return customerId;
        }

    }

}
