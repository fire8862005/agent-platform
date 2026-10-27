package com.example.agentplatform.springai;

import java.util.List;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;

/** 默认选择器：兼容现有行为，将所有已注册 provider 的工具交给本次请求。 */
public final class DefaultAgentToolResolver implements AgentToolResolver {

    private final List<ToolCallbackProvider> providers;

    public DefaultAgentToolResolver(List<ToolCallbackProvider> providers) {
        this.providers = List.copyOf(providers);
    }

    @Override
    public List<ToolCallback> resolve(AgentToolRequest request) {
        return providers.stream().flatMap(provider -> java.util.Arrays.stream(provider.getToolCallbacks())).toList();
    }

}
