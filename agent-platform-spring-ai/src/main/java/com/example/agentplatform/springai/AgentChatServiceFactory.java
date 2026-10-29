package com.example.agentplatform.springai;

import com.example.agentplatform.springai.config.AgentProperties;
import java.util.List;
import java.util.Objects;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallbackProvider;

/** 显式绑定每个 Agent 的 Client、工具与策略；不搜索容器中的工具或业务 Advisor。 */
public final class AgentChatServiceFactory {

    private final AgentRequestExecutor executor;

    private final AgentProperties properties;

    public AgentChatServiceFactory(AgentRequestExecutor executor, AgentProperties properties) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    public AgentChatService create(ChatClient client, ToolCallbackProvider... tools) {
        return create(client, new DefaultAgentToolResolver(List.of(tools)), new EvidencePolicy());
    }

    public AgentChatService create(ChatClient client, AgentToolResolver resolver) {
        return create(client, resolver, new EvidencePolicy());
    }

    public AgentChatService create(ChatClient client, AgentToolResolver resolver, EvidencePolicy policy) {
        return new AgentChatService(client, executor, properties, policy, resolver);
    }

    AgentProperties properties() {
        return properties;
    }

}
