package quick.start.boot.agentplatform.demo.config;

import java.time.Instant;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.util.Assert;
import quick.start.boot.agentplatform.mcp.client.McpAccessToken;
import quick.start.boot.agentplatform.mcp.client.McpAgentTools;
import quick.start.boot.agentplatform.mcp.client.McpTokenResolver;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentDefinition;

/** 本机单操作者示例；生产应用从认证上下文取得主体，通过企业凭据服务实现 resolver。 */
@Configuration(proxyBeanMethods = false)
@Profile("mcp-example")
public class DemoMcpConfiguration {

    @Bean
    McpTokenResolver demoMcpTokens(Environment environment) {
        return (connection, caller) -> {
            Assert.isTrue(
                    "business".equals(connection)
                            && environment.getRequiredProperty("sample.mcp.subject-id").equals(caller.subjectId())
                            && environment.getProperty("sample.mcp.tenant-id", "local").equals(caller.tenantId()),
                    "No MCP delegation for this caller");
            return new McpAccessToken(environment.getRequiredProperty("sample.mcp.token"),
                    Instant.parse(environment.getRequiredProperty("sample.mcp.expires-at")));
        };
    }

    @Bean
    McpExampleAgent mcpExampleAgent(ChatClient.Builder builder, AgentClientFactory factory, McpAgentTools mcp) {
        return new McpExampleAgent(
                factory.create(AgentDefinition.builder("mcp", builder.clone().defaultSystem("使用允许的远程工具回答问题").build())
                    .toolResolver(mcp::resolve)
                    .build()));
    }

    public record McpExampleAgent(AgentClient client) {
    }

}
