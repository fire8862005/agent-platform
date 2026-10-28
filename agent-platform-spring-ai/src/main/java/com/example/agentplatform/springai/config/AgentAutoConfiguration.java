package com.example.agentplatform.springai.config;

import com.example.agentplatform.springai.AgentChatService;
import com.example.agentplatform.springai.AgentToolResolver;
import com.example.agentplatform.springai.DefaultAgentToolResolver;
import com.example.agentplatform.springai.EvidencePolicy;
import com.example.agentplatform.springai.AgentRequestExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;

/** 提供默认问答装配，应用声明同类型 Bean 时自动退让。 */
@AutoConfiguration(afterName = { "org.springframework.ai.model.chat.client.autoconfigure.ChatClientAutoConfiguration",
        "org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration" })
@EnableConfigurationProperties(AgentProperties.class)
public class AgentAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    EvidencePolicy evidencePolicy() {
        return new EvidencePolicy();
    }

    @Bean
    @ConditionalOnMissingBean
    AgentToolResolver agentToolResolver(List<ToolCallbackProvider> providers) {
        return new DefaultAgentToolResolver(providers);
    }

    @Bean
    @ConditionalOnBean(ChatClient.Builder.class)
    @ConditionalOnMissingBean(ChatClient.class)
    ChatClient agentChatClient(ChatClient.Builder builder, AgentProperties properties) {
        if (!properties.systemPrompt().isBlank()) {
            builder.defaultSystem(properties.systemPrompt());
        }
        return builder.build();
    }

    @Bean
    @ConditionalOnBean(ObjectMapper.class)
    @ConditionalOnMissingBean
    AgentRequestExecutor agentRequestExecutor(AgentToolResolver toolResolver, ObjectMapper json,
            AgentProperties properties, ObjectProvider<ObservationRegistry> registries) {
        return new AgentRequestExecutor(toolResolver, json, properties,
                registries.getIfAvailable(() -> ObservationRegistry.NOOP));
    }

    @Bean
    @ConditionalOnBean({ ChatClient.class, AgentRequestExecutor.class })
    @ConditionalOnMissingBean
    AgentChatService agentChatService(ChatClient client, AgentRequestExecutor executor, AgentProperties properties,
            EvidencePolicy evidencePolicy) {
        return new AgentChatService(client, executor, properties, evidencePolicy);
    }

}
