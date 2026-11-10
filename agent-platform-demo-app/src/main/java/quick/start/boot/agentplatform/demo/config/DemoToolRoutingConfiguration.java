package quick.start.boot.agentplatform.demo.config;

import quick.start.boot.agentplatform.springai.AgentToolGroupRegistry;
import quick.start.boot.agentplatform.springai.AgentToolGroupResolver;
import quick.start.boot.agentplatform.springai.AgentToolResolver;
import quick.start.boot.agentplatform.springai.DefaultAgentToolResolver;
import java.util.List;
import java.util.Map;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** 分组与分类是可选业务组合，少量工具的默认接入无需启用这些 profile。 */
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
    @Profile("grouped-tools")
    AgentToolResolver groupedToolResolver(AgentToolGroupRegistry groups) {
        return AgentToolGroupResolver.byContext(groups, "toolGroup");
    }

    @Bean
    @Profile("custom-routing")
    AgentToolResolver classifiedToolResolver(AgentToolGroupRegistry groups) {
        // 只演示业务分类器的组合位置；关键词匹配不是生产分类器或权限判断。
        var routes = Map.of("本地", "local", "远程", "remote");
        return new AgentToolGroupResolver(groups,
                request -> routes.entrySet()
                    .stream()
                    .filter(route -> request.message().startsWith(route.getKey()))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElse(null));
    }

}
