package quick.start.boot.agentplatform.sample.remote;

import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.ai.support.ToolCallbacks;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RemoteToolProperties.class)
public class RemoteToolConfiguration {

    @Bean
    RemoteCustomerClient remoteCustomerClient(RestClient.Builder builder, RemoteToolProperties properties) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.connectTimeout());
        factory.setReadTimeout(properties.readTimeout());
        return new RemoteCustomerClient(
                builder.baseUrl(properties.remoteBaseUrl().toString()).requestFactory(factory).build());
    }

    @Bean
    ToolCallbackProvider remoteCustomerTools(RemoteCustomerClient tool) {
        return ToolCallbackProvider.from(ToolCallbacks.from(tool));
    }

}
