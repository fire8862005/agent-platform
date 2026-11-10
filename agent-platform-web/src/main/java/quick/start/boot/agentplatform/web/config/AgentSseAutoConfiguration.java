package quick.start.boot.agentplatform.web.config;

import quick.start.boot.agentplatform.web.AgentSseSupport;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.http.codec.ServerSentEvent;

/** 引入可选 Web 模块即可注入适配器，不创建路由或接管原生 Flux。 */
@AutoConfiguration
@ConditionalOnClass(ServerSentEvent.class)
@EnableConfigurationProperties(AgentSseProperties.class)
public class AgentSseAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    AgentSseSupport agentSseSupport(AgentSseProperties properties) {
        return new AgentSseSupport(properties);
    }

}
