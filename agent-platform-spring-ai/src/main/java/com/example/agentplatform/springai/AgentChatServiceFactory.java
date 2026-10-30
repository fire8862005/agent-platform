package com.example.agentplatform.springai;

import com.example.agentplatform.springai.config.AgentProperties;
import java.util.Objects;

/** 每个 Agent 只从完整定义创建，工具、策略和 ID 均以定义为准。 */
public final class AgentChatServiceFactory {

    private final AgentRequestExecutor executor;

    private final AgentProperties properties;

    public AgentChatServiceFactory(AgentRequestExecutor executor, AgentProperties properties) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    public AgentChatService create(AgentDefinition definition) {
        return new AgentChatService(Objects.requireNonNull(definition, "definition"), executor, properties);
    }

    AgentProperties properties() {
        return properties;
    }

}
