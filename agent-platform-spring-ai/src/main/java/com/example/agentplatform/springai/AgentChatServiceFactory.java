package com.example.agentplatform.springai;

import com.example.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import java.util.Objects;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallbackProvider;

/** 显式绑定每个 Agent 的 Client、工具与策略；不搜索容器中的工具或业务 Advisor。 */
public final class AgentChatServiceFactory {

    private final ObjectMapper json;

    private final AgentProperties properties;

    private final ObservationRegistry observations;

    public AgentChatServiceFactory(ObjectMapper json, AgentProperties properties, ObservationRegistry observations) {
        this.json = Objects.requireNonNull(json, "json");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.observations = Objects.requireNonNull(observations, "observations");
    }

    public AgentChatService create(ChatClient client, ToolCallbackProvider... tools) {
        return create(client, new DefaultAgentToolResolver(List.of(tools)), new EvidencePolicy());
    }

    public AgentChatService create(ChatClient client, AgentToolResolver resolver) {
        return create(client, resolver, new EvidencePolicy());
    }

    public AgentChatService create(ChatClient client, AgentToolResolver resolver, EvidencePolicy policy) {
        return new AgentChatService(client, new AgentRequestExecutor(resolver, json, properties, observations),
                properties, policy);
    }

}
