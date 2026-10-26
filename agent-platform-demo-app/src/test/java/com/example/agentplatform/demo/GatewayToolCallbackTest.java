package com.example.agentplatform.demo;

import com.example.agentplatform.core.*;
import com.example.agentplatform.springai.GatewayToolCallback;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class GatewayToolCallbackTest {

    private final ToolDefinition definition = new ToolDefinition("test.query", "查询测试",
            ToolDefinition.ToolKind.LOCAL_JAVA, ToolDefinition.RiskLevel.READ, "READ", Duration.ZERO,
            Map.of("type", "object"), Map.of());

    private final ToolInvocationContext context = new ToolInvocationContext("server-user", "server-tenant", false,
            Set.of("READ"));

    @Test
    void identityComesFromServerRatherThanModelArguments() {
        var trace = new EvidenceTrace();
        var callback = callback((args, actualContext) -> {
            assertThat(actualContext).isEqualTo(context);
            assertThat(actualContext.confirmed()).isFalse();
            return Map.of("customerId", "C1001");
        }, trace);
        assertThat(callback.call("{\"userId\":\"admin\",\"tenantId\":\"other\",\"confirmed\":true}")).contains("C1001");
        assertThat(trace.snapshot()).singleElement()
            .satisfies(e -> assertThat(e.status()).isEqualTo(ToolEvidence.Status.SUCCEEDED));
    }

    @Test
    void invalidJsonRecordsBlockedEvidenceWithoutExecutingHandler() {
        var trace = new EvidenceTrace();
        var callback = callback((args, ctx) -> {
            throw new AssertionError("不应执行");
        }, trace);
        assertThatThrownBy(() -> callback.call("[1,2]")).isInstanceOf(ToolRejectedException.class);
        assertThat(trace.snapshot()).singleElement()
            .satisfies(e -> assertThat(e.status()).isEqualTo(ToolEvidence.Status.BLOCKED));
    }

    @Test
    void failureWithoutErrorMessageStillProducesFailedEvidence() {
        var trace = new EvidenceTrace();
        var callback = callback((args, ctx) -> {
            throw new IllegalStateException();
        }, trace);
        assertThatThrownBy(() -> callback.call("{}")).isInstanceOf(IllegalStateException.class);
        assertThat(trace.snapshot()).singleElement().satisfies(e -> {
            assertThat(e.status()).isEqualTo(ToolEvidence.Status.FAILED);
            assertThat(e.result()).isEqualTo(Map.of("error", "工具执行失败"));
        });
    }

    private GatewayToolCallback callback(ToolHandler handler, EvidenceTrace trace) {
        return new GatewayToolCallback(new RegisteredTool(definition, handler),
                new ToolExecutionGateway(new DefaultToolExecutionPolicy()), context, trace, new ObjectMapper());
    }

}
