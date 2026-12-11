package quick.start.boot.agentplatform.springai;

/** 支持运行时注册、替换和移除 AgentClient 的注册表。 */
public interface MutableAgentRegistry extends AgentRegistry {

    /** 注册新助手；ID 已存在时应抛出 IllegalStateException。 */
    void register(AgentClient client);

    /** 替换已有助手；ID 尚未注册时应抛出 IllegalStateException。 */
    void replace(AgentClient client);

    /** 移除助手；不存在时返回 false。 */
    boolean remove(String agentId);

}
