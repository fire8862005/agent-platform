package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.springai.config.AgentProperties;
import java.util.Objects;

/** 每个 Agent 只从完整定义创建，工具、策略和 ID 均以定义为准。 */
public final class AgentClientFactory {

    private final AgentRequestExecutor executor;

    private final AgentProperties properties;

    public AgentClientFactory(AgentRequestExecutor executor, AgentProperties properties) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    public AgentClient create(AgentDefinition definition) {
        return new AgentClient(Objects.requireNonNull(definition, "definition"), executor, properties);
    }

    AgentProperties properties() {
        return properties;
    }

}
