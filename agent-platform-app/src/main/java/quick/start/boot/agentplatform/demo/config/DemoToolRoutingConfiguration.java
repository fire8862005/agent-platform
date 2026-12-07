package quick.start.boot.agentplatform.demo.config;

import quick.start.boot.agentplatform.springai.AgentToolGroupRegistry;
import quick.start.boot.agentplatform.springai.AgentToolGroupResolver;
import quick.start.boot.agentplatform.springai.AgentToolResolver;
import quick.start.boot.agentplatform.springai.DefaultAgentToolResolver;
import java.util.List;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** 分组是可选业务组合，少量工具的默认接入无需启用这些 profile。 */
@Configuration(proxyBeanMethods = false)
public class DemoToolRoutingConfiguration {

    @Bean
    @Profile("!grouped-tools & !custom-routing")
    AgentToolResolver demoToolResolver(@Qualifier("localCustomerTools") ToolCallbackProvider local,
            @Qualifier("remoteCustomerTools") ToolCallbackProvider remote) {
        return new DefaultAgentToolResolver(List.of(local, remote));
    }

    @Bean
    @Profile({ "grouped-tools", "custom-routing" })
    AgentToolGroupRegistry demoToolGroups(@Qualifier("localCustomerTools") ToolCallbackProvider local,
            @Qualifier("remoteCustomerTools") ToolCallbackProvider remote) {
        return AgentToolGroupRegistry.builder().providerGroup("local", local).providerGroup("remote", remote).build();
    }

    @Bean
    @Profile({ "grouped-tools", "custom-routing" })
    AgentToolResolver groupedToolResolver(AgentToolGroupRegistry groups) {
        return AgentToolGroupResolver.byContext(groups, "toolGroup");
    }

}
