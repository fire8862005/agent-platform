package quick.start.boot.agentplatform.springai;

/** 支持运行时注册、替换和移除 Agent 定义的注册表。 */
public interface MutableAgentRegistry extends AgentRegistry {

    /** 注册新定义；ID 已存在时应抛出 IllegalStateException。 */
    void register(AgentDefinition definition);

    /** 替换已有定义；ID 尚未注册时应抛出 IllegalStateException。 */
    void replace(AgentDefinition definition);

    /** 移除定义；不存在时返回 false。 */
    boolean remove(String agentId);

}
