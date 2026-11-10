package quick.start.boot.agentplatform.sample.local;

import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.ai.support.ToolCallbacks;

@Configuration(proxyBeanMethods = false)
public class LocalToolConfiguration {

    @Bean
    LocalCustomerTool localCustomerTool() {
        return new LocalCustomerTool();
    }

    @Bean
    ToolCallbackProvider localCustomerTools(LocalCustomerTool tool) {
        return ToolCallbackProvider.from(ToolCallbacks.from(tool));
    }

}
