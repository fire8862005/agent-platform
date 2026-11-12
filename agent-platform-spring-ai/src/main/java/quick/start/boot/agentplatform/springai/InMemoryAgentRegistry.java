package quick.start.boot.agentplatform.springai;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内注册表，适合 demo、测试和由业务自行管理生命周期的应用。
 *
 * <p>
 * 生产应用可以直接实现 {@link AgentRegistry}，避免把持久化和热更新规则带入平台。
 * </p>
 */
public final class InMemoryAgentRegistry implements MutableAgentRegistry {

    private final Map<String, AgentDefinition> definitions = new ConcurrentHashMap<>();

    @Override
    public Optional<AgentDefinition> find(String agentId) {
        if (agentId == null || agentId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(definitions.get(agentId));
    }

    /** 注册新 Agent；重复 ID 由调用方显式使用 replace。 */
    @Override
    public void register(AgentDefinition definition) {
        Objects.requireNonNull(definition, "definition");
        AgentDefinition previous = definitions.putIfAbsent(definition.id(), definition);
        if (previous != null) {
            throw new IllegalStateException("agent already registered: " + definition.id());
        }
    }

    /** 替换已有 Agent 定义，适用于业务侧完成配置校验后的热更新。 */
    @Override
    public void replace(AgentDefinition definition) {
        Objects.requireNonNull(definition, "definition");
        if (definitions.replace(definition.id(), definition) == null) {
            throw new IllegalStateException("agent is not registered: " + definition.id());
        }
    }

    @Override
    public boolean remove(String agentId) {
        return definitions.remove(agentId) != null;
    }

}
