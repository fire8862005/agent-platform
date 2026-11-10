package quick.start.boot.agentplatform.mcp.client;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@ConditionalOnProperty(prefix = "agent.platform.mcp.client", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(McpClientProperties.class)
public class McpClientAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean({ McpClientFactory.class, McpAgentTools.class })
    McpClientFactory mcpClientFactory(McpClientProperties properties, ObjectProvider<McpTokenResolver> tokens) {
        return new DefaultMcpClientFactory(properties, tokens.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    McpAgentTools mcpAgentTools(McpClientProperties properties, McpClientFactory clients) {
        return new McpAgentTools(properties, clients);
    }

}
