package quick.start.boot.agentplatform.demo.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentToolResolver;
import quick.start.boot.agentplatform.springai.EvidencePolicy;

/** 示例业务所需的会话记忆与默认 demo 助手；SSE 默认配置由可选 Web 模块装配。 */
@Configuration(proxyBeanMethods = false)
public class DemoConfiguration {

    @Bean
    @Primary
    AgentClient demoAgentClient(AgentClientFactory factory, ChatClient client, AgentToolResolver resolver,
            EvidencePolicy policy) {
        return factory.builder("demo", client.mutate()).toolResolver(resolver).evidencePolicy(policy).build();
    }

    @Bean
    ChatMemory demoChatMemory() {
        // 仅用于显式带 memoryConversationId 的会话示例；普通请求不安装记忆 Advisor。
        return MessageWindowChatMemory.builder().maxMessages(10).build();
    }

}
