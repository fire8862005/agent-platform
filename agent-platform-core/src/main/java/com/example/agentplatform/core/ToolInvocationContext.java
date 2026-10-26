package com.example.agentplatform.core;

public record ToolInvocationContext(String userId, String tenantId, boolean confirmed,
        java.util.Set<String> permissions) {
    public ToolInvocationContext(String userId, String tenantId, boolean confirmed) {
        this(userId, tenantId, confirmed, java.util.Set.of());
    }

    public ToolInvocationContext {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId 不能为空");
        }
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId 不能为空");
        }
        permissions = java.util.Set.copyOf(permissions);
    }
}
