package com.example.agentplatform.sample.remote;

import com.example.agentplatform.core.ToolDefinition;
import java.time.Duration;
import java.util.Map;

public final class RemoteToolCatalog {

    private RemoteToolCatalog() {
    }

    public static ToolDefinition customerQuery() {
        return new ToolDefinition("legacy.customer.query", "查询既有系统客户摘要", ToolDefinition.ToolKind.REMOTE_HTTP,
                ToolDefinition.RiskLevel.READ, "CUSTOMER_READ", Duration.ofMinutes(2),
                Map.of("type", "object", "required", new String[] { "customerId" }, "properties",
                        Map.of("customerId", Map.of("type", "string", "minLength", 1)), "additionalProperties", false),
                Map.of("type", "object", "required", new String[] { "customerId" }));
    }

}
