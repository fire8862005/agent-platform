package quick.start.boot.agentplatform.springai.config;

import quick.start.boot.agentplatform.core.ExecutionEventSink;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentToolResolver;
import quick.start.boot.agentplatform.springai.DefaultAgentToolResolver;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentRegistry;
import quick.start.boot.agentplatform.springai.AgentRoutePolicy;
import quick.start.boot.agentplatform.springai.AgentRuntime;
import quick.start.boot.agentplatform.springai.AgentExecutionLimits;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.InMemoryAgentRegistry;
import quick.start.boot.agentplatform.springai.MutableAgentRegistry;
import quick.start.boot.agentplatform.springai.ToolResultPolicy;
import quick.start.boot.agentplatform.springai.AgentExecutionMetrics;
import tools.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;

/** 提供默认问答装配，应用声明同类型 Bean 时自动退让。 */
@AutoConfiguration(afterName = { "org.springframework.ai.model.chat.client.autoconfigure.ChatClientAutoConfiguration",
        "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration" })
@EnableConfigurationProperties(AgentProperties.class)
public class AgentAutoConfiguration {

    @Bean
    @ConditionalOnBean(MeterRegistry.class)
    @ConditionalOnMissingBean
    AgentExecutionMetrics agentExecutionMetrics(MeterRegistry registry) {
        return new quick.start.boot.agentplatform.springai.MicrometerAgentExecutionMetrics(registry);
    }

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
            ObjectProvider<ToolResultPolicy> resultPolicies, ObjectProvider<AgentExecutionMetrics> metrics) {
        return new AgentRequestExecutor(toolResolver, json, properties,
                registries.getIfAvailable(() -> ObservationRegistry.NOOP),
                eventSinks.getIfAvailable(() -> ExecutionEventSink.NOOP),
                limits.getIfAvailable(() -> AgentExecutionLimits.DEFAULT),
                resultPolicies.getIfAvailable(() -> ToolResultPolicy.DEFAULT),
                metrics.getIfAvailable(() -> AgentExecutionMetrics.NOOP));
    }

    @Bean
    @ConditionalOnBean(AgentRequestExecutor.class)
    @ConditionalOnMissingBean
    AgentClientFactory agentClientFactory(AgentRequestExecutor executor, AgentProperties properties) {
        return new AgentClientFactory(executor, properties);
    }

    @Bean
    @ConditionalOnMissingBean
    AgentRoutePolicy agentRoutePolicy() {
        return AgentRoutePolicy.identity();
    }

    @Bean
    @ConditionalOnMissingBean(AgentRegistry.class)
    MutableAgentRegistry agentRegistry(ObjectProvider<AgentDefinition> definitions) {
        var registry = new InMemoryAgentRegistry();
        definitions.orderedStream().forEach(registry::register);
        return registry;
    }

    @Bean
    @ConditionalOnBean({ AgentRegistry.class, AgentClientFactory.class })
    @ConditionalOnMissingBean
    AgentRuntime agentRuntime(AgentRegistry registry, AgentClientFactory factory, AgentRoutePolicy routePolicy) {
        return new AgentRuntime(registry, factory, routePolicy);
    }

    @Bean
    @ConditionalOnBean(ChatClient.class)
    @ConditionalOnSingleCandidate(ChatClient.class)
    @ConditionalOnMissingBean(AgentDefinition.class)
    AgentDefinition defaultAgentDefinition(ChatClient client, AgentToolResolver resolver, EvidencePolicy policy) {
        return AgentDefinition.builder("default", client).toolResolver(resolver).evidencePolicy(policy).build();
    }

    @Bean
    @ConditionalOnBean({ AgentDefinition.class, AgentClientFactory.class })
    @ConditionalOnSingleCandidate(AgentDefinition.class)
    @ConditionalOnMissingBean
    AgentClient agentClient(AgentDefinition definition, AgentClientFactory factory) {
        return factory.create(definition);
    }

}
