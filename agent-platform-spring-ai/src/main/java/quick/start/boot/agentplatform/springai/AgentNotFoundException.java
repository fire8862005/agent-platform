package quick.start.boot.agentplatform.springai;

/** Agent 注册表中不存在目标定义时抛出的边界异常。 */
public final class AgentNotFoundException extends RuntimeException {

    public AgentNotFoundException(String agentId) {
        super("agent not found: " + agentId
                + "; register an AgentDefinition in InMemoryAgentRegistry or provide an AgentRegistry implementation."
                + " ChatClient beans are not registered automatically.");
    }

}
