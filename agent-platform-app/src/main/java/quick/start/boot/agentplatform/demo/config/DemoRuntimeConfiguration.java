package quick.start.boot.agentplatform.demo.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import quick.start.boot.agentplatform.demo.CustomerAgentDelegationTool;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import tools.jackson.databind.ObjectMapper;

/** AgentClient Bean 自动进入默认注册表；工具和策略只来自各自声明。 */
@Configuration(proxyBeanMethods = false)
@Profile("runtime-examples")
public class DemoRuntimeConfiguration {

    @Bean
    AgentClient customerAgentClient(AgentClientFactory factory, ChatClient.Builder builder,
            @Qualifier("localCustomerTools") ToolCallbackProvider customerTools, EvidencePolicy policy) {
        var customerBuilder = builder.clone().defaultSystem("你是客户查询助手，使用工具查询客户信息。");
        return factory.builder("customer", customerBuilder).tools(customerTools).evidencePolicy(policy).build();
    }

    @Bean
    AgentClient assistantAgentClient(AgentClientFactory factory, ChatClient.Builder builder) {
        var assistantBuilder = builder.clone().defaultSystem("你是通用问答助手，没有客户查询工具。");
        return factory.builder("assistant", assistantBuilder).build();
    }

    @Bean
    AgentClient coordinatorAgentClient(AgentClientFactory factory, ChatClient.Builder builder, ObjectMapper json) {
        var coordinatorBuilder = builder.clone().defaultSystem("客户信息问题必须委派客户助手查询，再根据子助手结果回答。");
        return factory.builder("coordinator", coordinatorBuilder)
            .tools(ToolCallbackProvider.from(new CustomerAgentDelegationTool(json)))
            .build();
    }

}
