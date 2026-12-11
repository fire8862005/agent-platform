package quick.start.boot.agentplatform.springai.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;

class AgentClientFactoryConfiguration {

    @Bean
    @ConditionalOnBean(AgentRequestExecutor.class)
    @ConditionalOnMissingBean
    AgentClientFactory agentClientFactory(AgentRequestExecutor executor, AgentProperties properties) {
        return new AgentClientFactory(executor, properties);
    }

}
