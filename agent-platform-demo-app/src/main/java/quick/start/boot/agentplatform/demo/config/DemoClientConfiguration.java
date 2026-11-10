package quick.start.boot.agentplatform.demo.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("custom-client")
public class DemoClientConfiguration {

    @Bean
    ChatClient businessChatClient(ChatClient.Builder builder) {
        // 使用 Boot 注入的 Builder，保留原生观测和自定义器。
        return builder.defaultSystem("你是演示业务助手，简洁回答，并区分工具数据与模型生成内容。")
            .defaultOptions(ChatOptions.builder().temperature(0.2).maxTokens(512).build())
            .build();
    }

}
