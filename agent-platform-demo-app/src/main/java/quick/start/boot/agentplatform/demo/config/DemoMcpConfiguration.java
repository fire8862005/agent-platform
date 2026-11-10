package quick.start.boot.agentplatform.demo.config;

import quick.start.boot.agentplatform.springai.AgentDefinition;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import java.time.Duration;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** 显式启用并指定可信 MCP 地址；Client 负责协议，平台仅复用原生工具。 */
@Configuration(proxyBeanMethods = false)
@Profile("mcp-example")
public class DemoMcpConfiguration {

    @Bean(destroyMethod = "close")
    McpSyncClient demoMcpClient(@Value("${sample.mcp.base-url}") String baseUrl,
            @Value("${sample.mcp.token:}") String token) {
        var transportBuilder = HttpClientStreamableHttpTransport.builder(baseUrl)
            .endpoint("/mcp")
            .connectTimeout(Duration.ofSeconds(5));
        if (!token.isBlank()) {
            transportBuilder.customizeRequest(request -> request.header("Authorization", "Bearer " + token));
        }
        var transport = transportBuilder.build();
        var client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(10)).build();
        try {
            client.initialize();
            return client;
        }
        catch (RuntimeException error) {
            client.close();
            throw error;
        }
    }

    @Bean
    AgentDefinition mcpAgentDefinition(ChatClient.Builder builder, McpSyncClient demoMcpClient) {
        var tools = SyncMcpToolCallbackProvider.builder()
            .mcpClients(demoMcpClient)
            .toolContextToMcpMetaConverter(context -> {
                Object requestRef = context.getContext().get("requestRef");
                return requestRef instanceof String value ? java.util.Map.of("requestRef", value) : java.util.Map.of();
            })
            .build();
        return AgentDefinition.builder("mcp", builder.clone().defaultSystem("使用允许的远程工具回答问题").build())
            .tools(tools)
            .build();
    }

}
