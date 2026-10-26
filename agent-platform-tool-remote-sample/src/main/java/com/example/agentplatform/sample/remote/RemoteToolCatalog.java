package com.example.agentplatform.sample.remote;

import com.example.agentplatform.core.ToolDefinition;
import com.example.agentplatform.core.ToolArgument;
import java.time.Duration;
import java.util.Map;

public final class RemoteToolCatalog {

    public static final String CUSTOMER_QUERY = "legacy.customer.query";

    public static final String REQUIRED_PERMISSION = "CUSTOMER_READ";

    public static final ToolArgument<String> CUSTOMER_ID = new ToolArgument<>("customerId", String.class);

    private static final Duration RESULT_TTL = Duration.ofMinutes(2);

    private RemoteToolCatalog() {
    }

    public static ToolDefinition customerQuery() {
        return new ToolDefinition(CUSTOMER_QUERY, "查询既有系统客户摘要", ToolDefinition.ToolKind.REMOTE_HTTP,
                ToolDefinition.RiskLevel.READ, REQUIRED_PERMISSION, RESULT_TTL,
                Map.of("type", "object", "required", new String[] { CUSTOMER_ID.name() }, "properties",
                        Map.of(CUSTOMER_ID.name(), Map.of("type", "string", "minLength", 1)), "additionalProperties",
                        false),
                Map.of("type", "object", "required", new String[] { CUSTOMER_ID.name() }));
    }

}
