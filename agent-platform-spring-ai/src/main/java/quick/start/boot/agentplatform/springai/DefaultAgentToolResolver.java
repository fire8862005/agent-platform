package quick.start.boot.agentplatform.springai;

import java.util.List;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;

/** 默认选择器：仅选择构造时显式传入的 provider，不扫描容器中的工具。 */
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
