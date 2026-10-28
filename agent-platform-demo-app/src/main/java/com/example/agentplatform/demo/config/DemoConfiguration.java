package com.example.agentplatform.demo.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Bean;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;

/** 示例业务所需的会话记忆；SSE 默认配置由可选 Web 模块装配。 */
@Configuration(proxyBeanMethods = false)
public class DemoConfiguration {

    @Bean
    ChatMemory demoChatMemory() {
        // 仅用于显式带 conversationId 的会话示例；普通请求不安装记忆 Advisor。
        return MessageWindowChatMemory.builder().maxMessages(10).build();
    }

}
