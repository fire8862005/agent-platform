package com.example.agentplatform.core;

import java.util.Map;

public final class DefaultToolExecutionPolicy implements ToolExecutionPolicy {

    @Override
    public void checkPermission(ToolDefinition d, ToolInvocationContext c) {
        if (d.requiredPermission() != null && !c.permissions().contains(d.requiredPermission())) {
            throw new ToolRejectedException("无权调用工具");
        }
    }

    @Override
    public void checkArguments(ToolDefinition d, Map<String, Object> a) {
        if (a == null) {
            throw new ToolRejectedException("工具参数不能为空");
        }
    }

    @Override
    public void checkConfirmation(ToolDefinition d, ToolInvocationContext c) {
        if (d.risk() == ToolDefinition.RiskLevel.HIGH && !c.confirmed()) {
            throw new ConfirmationRequiredException(d.name());
        }
    }

    @Override
    public Object sanitizeResult(ToolDefinition d, Object result, ToolInvocationContext c) {
        return result;
    }

}
