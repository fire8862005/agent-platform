package quick.start.boot.agentplatform.springai.config;

import java.util.Objects;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.context.annotation.Bean;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentRegistry;
import quick.start.boot.agentplatform.springai.AgentToolResolver;
import quick.start.boot.agentplatform.springai.EvidencePolicy;

class AgentDefaultClientConfiguration {

    @Bean
    @ConditionalOnBean({ ChatClient.class, AgentClientFactory.class })
    @ConditionalOnSingleCandidate(ChatClient.class)
    @ConditionalOnMissingBean({ AgentClient.class, AgentRegistry.class })
    AgentClient agentClient(ChatClient client, AgentClientFactory factory, AgentToolResolver resolver,
            EvidencePolicy policy) {
        ChatClient.Builder builder = Objects.requireNonNull(client.mutate(), "ChatClient.mutate() returned null");
        return factory.builder("default", builder).toolResolver(resolver).evidencePolicy(policy).build();
    }

}
