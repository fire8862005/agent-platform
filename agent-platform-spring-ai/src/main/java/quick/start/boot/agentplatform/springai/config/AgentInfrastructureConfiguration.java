package quick.start.boot.agentplatform.springai.config;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import quick.start.boot.agentplatform.core.ExecutionEventSink;
import quick.start.boot.agentplatform.springai.AgentExecutionLimits;
import quick.start.boot.agentplatform.springai.AgentExecutionMetrics;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentRoutePolicy;
import quick.start.boot.agentplatform.springai.AgentToolResolver;
import quick.start.boot.agentplatform.springai.DefaultAgentToolResolver;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import quick.start.boot.agentplatform.springai.MicrometerAgentExecutionMetrics;
import quick.start.boot.agentplatform.springai.ToolResultPolicy;
import tools.jackson.databind.ObjectMapper;

class AgentInfrastructureConfiguration {

    @Bean
    @ConditionalOnBean(MeterRegistry.class)
    @ConditionalOnMissingBean
    AgentExecutionMetrics agentExecutionMetrics(MeterRegistry registry) {
        return new MicrometerAgentExecutionMetrics(registry);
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
    @ConditionalOnMissingBean
    AgentRoutePolicy agentRoutePolicy() {
        return AgentRoutePolicy.identity();
    }

}
