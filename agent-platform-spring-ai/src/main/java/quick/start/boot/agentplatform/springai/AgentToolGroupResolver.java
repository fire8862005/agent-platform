package quick.start.boot.agentplatform.springai;

import java.util.List;
import java.util.Objects;
import org.springframework.ai.tool.ToolCallback;

/** 将业务侧的轻量组选择与通用工具组目录组合成 AgentToolResolver。 */
public final class AgentToolGroupResolver implements AgentToolResolver {

    private final AgentToolGroupRegistry registry;

    private final AgentToolGroupSelector selector;

    public AgentToolGroupResolver(AgentToolGroupRegistry registry, AgentToolGroupSelector selector) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.selector = Objects.requireNonNull(selector, "selector");
    }

    public static AgentToolGroupResolver byContext(AgentToolGroupRegistry registry, String contextKey) {
        Objects.requireNonNull(contextKey, "contextKey");
        return new AgentToolGroupResolver(registry, request -> {
            Object value = request.context().get(contextKey);
            return value == null ? null : value.toString();
        });
    }

    @Override
    public List<ToolCallback> resolve(AgentToolRequest request) {
        return registry.tools(selector.select(request));
    }

}
