package quick.start.boot.agentplatform.mcp.client;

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
    @ConditionalOnMissingBean
    McpAgentTools mcpAgentTools(McpClientProperties properties, McpTokenResolver tokens) {
        return new McpAgentTools(properties, tokens);
    }

}
