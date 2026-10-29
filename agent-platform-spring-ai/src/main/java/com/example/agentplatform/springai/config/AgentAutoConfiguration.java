package com.example.agentplatform.springai.config;

import com.example.agentplatform.core.ExecutionEventSink;
import com.example.agentplatform.springai.AgentChatService;
import com.example.agentplatform.springai.AgentChatServiceFactory;
import com.example.agentplatform.springai.AgentToolResolver;
import com.example.agentplatform.springai.DefaultAgentToolResolver;
import com.example.agentplatform.springai.EvidencePolicy;
import com.example.agentplatform.springai.AgentRequestExecutor;
import com.example.agentplatform.springai.AgentRegistry;
import com.example.agentplatform.springai.AgentRuntime;
import com.example.agentplatform.springai.AgentExecutionLimits;
import com.example.agentplatform.springai.InMemoryAgentRegistry;
import com.example.agentplatform.springai.ToolResultPolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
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
    AgentToolResolver agentToolResolver() {
        return new DefaultAgentToolResolver(List.of());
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
            AgentProperties properties, ObjectProvider<ObservationRegistry> registries,
            ObjectProvider<ExecutionEventSink> eventSinks, ObjectProvider<AgentExecutionLimits> limits,
            ObjectProvider<ToolResultPolicy> resultPolicies) {
        return new AgentRequestExecutor(toolResolver, json, properties,
                registries.getIfAvailable(() -> ObservationRegistry.NOOP),
                eventSinks.getIfAvailable(() -> ExecutionEventSink.NOOP),
                limits.getIfAvailable(() -> AgentExecutionLimits.DEFAULT),
                resultPolicies.getIfAvailable(() -> ToolResultPolicy.DEFAULT));
    }

    @Bean
    @ConditionalOnBean(AgentRequestExecutor.class)
    @ConditionalOnMissingBean
    AgentChatServiceFactory agentChatServiceFactory(AgentRequestExecutor executor, AgentProperties properties) {
        return new AgentChatServiceFactory(executor, properties);
    }

    @Bean
    @ConditionalOnMissingBean(AgentRegistry.class)
    InMemoryAgentRegistry agentRegistry() {
        return new InMemoryAgentRegistry();
    }

    @Bean
    @ConditionalOnBean({ AgentRegistry.class, AgentChatServiceFactory.class })
    @ConditionalOnMissingBean
    AgentRuntime agentRuntime(AgentRegistry registry, AgentChatServiceFactory factory) {
        return new AgentRuntime(registry, factory);
    }

    @Bean
    @ConditionalOnBean({ ChatClient.class, AgentChatServiceFactory.class })
    @ConditionalOnSingleCandidate(ChatClient.class)
    @ConditionalOnMissingBean
    AgentChatService agentChatService(ChatClient client, AgentChatServiceFactory factory, AgentToolResolver resolver,
            EvidencePolicy evidencePolicy) {
        return factory.create(client, resolver, evidencePolicy);
    }

}
