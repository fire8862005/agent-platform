package com.example.agentplatform.core;

import java.util.Map;

public interface ToolExecutionPolicy {

    void checkPermission(ToolDefinition definition, ToolInvocationContext context);

    void checkArguments(ToolDefinition definition, Map<String, Object> arguments);

    void checkConfirmation(ToolDefinition definition, ToolInvocationContext context);

    Object sanitizeResult(ToolDefinition definition, Object result, ToolInvocationContext context);

}
