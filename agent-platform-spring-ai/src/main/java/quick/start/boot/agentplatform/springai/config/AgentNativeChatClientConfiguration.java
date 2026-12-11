package quick.start.boot.agentplatform.springai.config;

import java.util.Objects;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.context.annotation.Bean;

class AgentNativeChatClientConfiguration {

    @Bean
    @ConditionalOnBean(ChatClient.Builder.class)
    @ConditionalOnSingleCandidate(ChatClient.Builder.class)
    @ConditionalOnMissingBean(ChatClient.class)
    ChatClient agentChatClient(ChatClient.Builder builder, AgentProperties properties) {
        ChatClient.Builder copy = Objects.requireNonNull(builder.clone(), "ChatClient.Builder.clone() returned null");
        if (copy == builder) {
            throw new IllegalArgumentException("ChatClient.Builder.clone() must return an isolated copy");
        }
        if (!properties.systemPrompt().isBlank()) {
            copy.defaultSystem(properties.systemPrompt());
        }
        return copy.build();
    }

}
