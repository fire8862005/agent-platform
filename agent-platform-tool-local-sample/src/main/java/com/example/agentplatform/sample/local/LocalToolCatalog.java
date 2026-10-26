package com.example.agentplatform.sample.local;

import com.example.agentplatform.core.ToolDefinition;
import java.time.Duration;
import java.util.Map;

public final class LocalToolCatalog {

    private LocalToolCatalog() {
    }

    public static ToolDefinition customerQuery() {
        return new ToolDefinition("crm.customer.query", "查询客户摘要", ToolDefinition.ToolKind.LOCAL_JAVA,
                ToolDefinition.RiskLevel.READ, "CUSTOMER_READ", Duration.ofMinutes(5),
                Map.of("type", "object", "required", new String[] { "customerId" }, "properties",
                        Map.of("customerId", Map.of("type", "string", "minLength", 1)), "additionalProperties", false),
                Map.of("type", "object", "required", new String[] { "customerId", "status" }));
    }

}
