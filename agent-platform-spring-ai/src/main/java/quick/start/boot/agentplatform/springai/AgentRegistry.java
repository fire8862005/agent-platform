package quick.start.boot.agentplatform.springai;

import java.util.Optional;

/**
 * Agent 定义查询目录。
 *
 * <p>
 * 定义的来源、缓存、版本和热更新由业务应用决定。需要运行时写入时实现 {@link MutableAgentRegistry}。
 * </p>
 */
@FunctionalInterface
public interface AgentRegistry {

    Optional<AgentDefinition> find(String agentId);

    /** 业务可按可信请求选择模型变体；默认实现沿用静态定义。 */
    default Optional<AgentDefinition> find(String agentId, AgentToolRequest request) {
        return find(agentId);
    }

}
