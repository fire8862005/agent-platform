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

    private final Map<String, AgentClient> clients = new ConcurrentHashMap<>();

    @Override
    public Optional<AgentClient> find(String agentId) {
        if (agentId == null || agentId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(clients.get(agentId));
    }

    /** 注册新助手；重复 ID 由调用方显式使用 replace。 */
    @Override
    public void register(AgentClient client) {
        Objects.requireNonNull(client, "client");
        AgentClient previous = clients.putIfAbsent(client.id(), client);
        if (previous != null) {
            throw new IllegalStateException("agent already registered: " + client.id());
        }
    }

    /** 替换已有助手，适用于业务侧完成配置校验后的热更新；不影响已开始执行的请求。 */
    @Override
    public void replace(AgentClient client) {
        Objects.requireNonNull(client, "client");
        if (clients.replace(client.id(), client) == null) {
            throw new IllegalStateException("agent is not registered: " + client.id());
        }
    }

    @Override
    public boolean remove(String agentId) {
        return clients.remove(agentId) != null;
    }

}
