package com.example.agentplatform.core;

import java.util.Map;

@FunctionalInterface
public interface ToolHandler {

    Object execute(Map<String, Object> arguments, ToolInvocationContext context);

}
