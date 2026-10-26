package com.example.agentplatform.core;

/** 将工具契约和执行实现绑定；模型只能访问应用注册的能力。 */
public record RegisteredTool(ToolDefinition definition, ToolHandler handler) {
}
