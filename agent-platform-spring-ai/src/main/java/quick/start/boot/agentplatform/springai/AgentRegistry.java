package quick.start.boot.agentplatform.springai;

import java.util.Optional;

/**
 * Agent 运行客户端查询目录。
 *
 * <p>
 * 助手的来源、缓存、版本和热更新由业务应用决定。需要运行时写入时实现 {@link MutableAgentRegistry}。
 * </p>
 */
@FunctionalInterface
public interface AgentRegistry {

    Optional<AgentClient> find(String agentId);

    /** 业务可按可信请求选择模型或能力变体；默认实现沿用静态注册的 AgentClient。 */
    default Optional<AgentClient> find(String agentId, AgentToolRequest request) {
        return find(agentId);
    }

}
