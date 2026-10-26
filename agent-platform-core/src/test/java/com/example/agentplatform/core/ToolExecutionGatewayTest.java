package com.example.agentplatform.core;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ToolExecutionGatewayTest {

    @Test
    void missingPermissionBlocksBeforeBusinessExecution() {
        var gateway = new ToolExecutionGateway(new DefaultToolExecutionPolicy());
        var definition = new ToolDefinition("customer.query", "查询", ToolDefinition.ToolKind.LOCAL_JAVA,
                ToolDefinition.RiskLevel.READ, "CUSTOMER_READ", Duration.ZERO, Map.of(), Map.of());
        var trace = new EvidenceTrace();
        assertThatThrownBy(() -> gateway.execute(definition, (args, ctx) -> {
            throw new AssertionError("不应执行业务");
        }, Map.of(), new ToolInvocationContext("U1", "T1", false), trace)).isInstanceOf(ToolRejectedException.class);
        assertThat(trace.snapshot()).singleElement()
            .satisfies(e -> assertThat(e.status()).isEqualTo(ToolEvidence.Status.BLOCKED));
    }

    @Test
    void highRiskToolRequiresConfirmation() {
        var gateway = new ToolExecutionGateway(new DefaultToolExecutionPolicy());
        var definition = new ToolDefinition("order.cancel", "取消订单", ToolDefinition.ToolKind.REMOTE_HTTP,
                ToolDefinition.RiskLevel.HIGH, "ORDER_CANCEL", Duration.ZERO, Map.of(), Map.of());
        var trace = new EvidenceTrace();
        assertThatThrownBy(() -> gateway.execute(definition, (args, ctx) -> "done", Map.of("id", "O1"),
                new ToolInvocationContext("U1", "T1", false, java.util.Set.of("ORDER_CANCEL")), trace))
            .isInstanceOf(ConfirmationRequiredException.class);
        assertThat(trace.snapshot()).singleElement()
            .satisfies(e -> assertThat(e.status()).isEqualTo(ToolEvidence.Status.BLOCKED));
    }

}
