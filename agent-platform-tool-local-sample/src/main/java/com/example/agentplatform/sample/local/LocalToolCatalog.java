package com.example.agentplatform.sample.local;

import com.example.agentplatform.core.ToolDefinition;
import com.example.agentplatform.core.ToolArgument;
import java.time.Duration;
import java.util.Map;

public final class LocalToolCatalog {

    public static final String CUSTOMER_QUERY = "crm.customer.query";

    public static final String REQUIRED_PERMISSION = "CUSTOMER_READ";

    public static final ToolArgument<String> CUSTOMER_ID = new ToolArgument<>("customerId", String.class);

    private static final Duration RESULT_TTL = Duration.ofMinutes(5);

    private LocalToolCatalog() {
    }

    public static ToolDefinition customerQuery() {
        return new ToolDefinition(CUSTOMER_QUERY, "查询客户摘要", ToolDefinition.ToolKind.LOCAL_JAVA,
                ToolDefinition.RiskLevel.READ, REQUIRED_PERMISSION, RESULT_TTL,
                Map.of("type", "object", "required", new String[] { CUSTOMER_ID.name() }, "properties",
                        Map.of(CUSTOMER_ID.name(), Map.of("type", "string", "minLength", 1)), "additionalProperties",
                        false),
                Map.of("type", "object", "required", new String[] { CUSTOMER_ID.name(), "status" }));
    }

}
