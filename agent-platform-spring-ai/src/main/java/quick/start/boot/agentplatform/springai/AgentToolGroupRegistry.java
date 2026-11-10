package quick.start.boot.agentplatform.springai;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;

/** 通用工具组目录；只维护组到回调的映射，不判断领域或权限。 */
public final class AgentToolGroupRegistry {

    private final Map<String, List<ToolCallback>> groups;

    private AgentToolGroupRegistry(Map<String, List<ToolCallback>> groups) {
        this.groups = Map.copyOf(groups);
    }

    public static Builder builder() {
        return new Builder();
    }

    public List<ToolCallback> tools(String group) {
        return group == null ? List.of() : groups.getOrDefault(group, List.of());
    }

    public Set<String> groups() {
        return groups.keySet();
    }

    public static final class Builder {

        private final Map<String, List<ToolCallback>> groups = new LinkedHashMap<>();

        public Builder group(String name, Collection<? extends ToolCallback> tools) {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("工具组名称不能为空");
            }
            if (groups.containsKey(name)) {
                throw new IllegalArgumentException("工具组已注册: " + name);
            }
            Objects.requireNonNull(tools, "tools");
            var copy = new ArrayList<ToolCallback>(tools.size());
            for (ToolCallback tool : tools) {
                copy.add(Objects.requireNonNull(tool, "tools 中不能包含 null"));
            }
            groups.put(name, List.copyOf(copy));
            return this;
        }

        public Builder group(String name, ToolCallback... tools) {
            return group(name, List.of(tools));
        }

        public Builder providerGroup(String name, ToolCallbackProvider provider) {
            Objects.requireNonNull(provider, "provider");
            return group(name, List.of(provider.getToolCallbacks()));
        }

        public AgentToolGroupRegistry build() {
            return new AgentToolGroupRegistry(groups);
        }

    }

}
