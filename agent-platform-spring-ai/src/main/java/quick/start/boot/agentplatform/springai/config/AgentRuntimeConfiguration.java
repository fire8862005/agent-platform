package quick.start.boot.agentplatform.springai.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import quick.start.boot.agentplatform.springai.AgentRegistry;
import quick.start.boot.agentplatform.springai.AgentRoutePolicy;
import quick.start.boot.agentplatform.springai.AgentRuntime;

class AgentRuntimeConfiguration {

    @Bean
    @ConditionalOnBean(AgentRegistry.class)
    @ConditionalOnMissingBean
    AgentRuntime agentRuntime(AgentRegistry registry, AgentProperties properties, AgentRoutePolicy routePolicy) {
        return new AgentRuntime(registry, properties, routePolicy);
    }

}
