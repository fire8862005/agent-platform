package com.example.agentplatform.core;

import java.time.Duration;
import java.util.Map;

public record ToolDefinition(String name, String description, ToolKind kind, RiskLevel risk, String requiredPermission,
        Duration resultTtl, Map<String, Object> inputSchema, Map<String, Object> outputSchema) {
    public ToolDefinition {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("工具名不能为空");
        }
        if (kind == null || risk == null) {
            throw new IllegalArgumentException("工具类型和风险不能为空");
        }
        resultTtl = resultTtl == null ? Duration.ZERO : resultTtl;
        inputSchema = inputSchema == null ? Map.of() : Map.copyOf(inputSchema);
        outputSchema = outputSchema == null ? Map.of() : Map.copyOf(outputSchema);
    }

    public enum ToolKind {

        LOCAL_JAVA, REMOTE_HTTP, MCP

    }

    public enum RiskLevel {

        READ, WRITE, HIGH

    }
}
