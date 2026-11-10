package quick.start.boot.agentplatform.demo.config;

import quick.start.boot.agentplatform.demo.CustomerAgentDelegationTool;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** 定义 Bean 自动进入默认注册表；工具和策略只来自各自定义。 */
@Configuration(proxyBeanMethods = false)
@Profile("runtime-examples")
public class DemoRuntimeConfiguration {

    @Bean
    AgentDefinition customerAgentDefinition(ChatClient.Builder builder,
            @Qualifier("localCustomerTools") ToolCallbackProvider customerTools, EvidencePolicy policy) {
        var customerClient = builder.clone().defaultSystem("你是客户查询助手，使用工具查询客户信息。").build();
        return AgentDefinition.builder("customer", customerClient).tools(customerTools).evidencePolicy(policy).build();
    }

    @Bean
    AgentDefinition assistantAgentDefinition(ChatClient.Builder builder) {
        var assistantClient = builder.clone().defaultSystem("你是通用问答助手，没有客户查询工具。").build();
        return AgentDefinition.builder("assistant", assistantClient).build();
    }

    @Bean
    AgentDefinition coordinatorAgentDefinition(ChatClient.Builder builder, ObjectMapper json) {
        var client = builder.clone().defaultSystem("客户信息问题必须委派客户助手查询，再根据子助手结果回答。").build();
        return AgentDefinition.builder("coordinator", client)
            .tools(ToolCallbackProvider.from(new CustomerAgentDelegationTool(json)))
            .build();
    }

}
