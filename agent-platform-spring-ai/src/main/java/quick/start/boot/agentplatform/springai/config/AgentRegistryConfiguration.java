package quick.start.boot.agentplatform.springai.config;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentRegistry;
import quick.start.boot.agentplatform.springai.InMemoryAgentRegistry;
import quick.start.boot.agentplatform.springai.MutableAgentRegistry;

class AgentRegistryConfiguration {

    @Bean
    @ConditionalOnMissingBean(AgentRegistry.class)
    MutableAgentRegistry agentRegistry(ObjectProvider<AgentClient> clients) {
        var registry = new InMemoryAgentRegistry();
        clients.orderedStream().forEach(registry::register);
        return registry;
    }

}
