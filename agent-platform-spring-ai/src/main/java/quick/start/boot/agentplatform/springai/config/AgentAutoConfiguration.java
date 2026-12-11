package quick.start.boot.agentplatform.springai.config;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Import;

/** 按无环顺序装配基础设施、原生 ChatClient、默认 AgentClient、注册表与路由运行时。 */
@AutoConfiguration(afterName = { "org.springframework.ai.model.chat.client.autoconfigure.ChatClientAutoConfiguration",
        "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration" })
@EnableConfigurationProperties(AgentProperties.class)
@Import({ AgentInfrastructureConfiguration.class, AgentClientFactoryConfiguration.class,
        AgentNativeChatClientConfiguration.class, AgentDefaultClientConfiguration.class,
        AgentRegistryConfiguration.class, AgentRuntimeConfiguration.class })
public class AgentAutoConfiguration {

}
