package com.example.agentplatform.demo;

import com.example.agentplatform.core.*;
import com.example.agentplatform.sample.local.LocalCustomerTool;
import com.example.agentplatform.sample.local.LocalToolCatalog;
import com.example.agentplatform.sample.remote.RemoteCustomerClient;
import com.example.agentplatform.sample.remote.RemoteToolCatalog;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.ai.chat.client.ChatClient;
import com.example.agentplatform.springai.AgentChatService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;

@SpringBootApplication(scanBasePackages = "com.example.agentplatform")
public class AgentPlatformApplication {

    public static void main(String[] args) {
        SpringApplication.run(AgentPlatformApplication.class, args);
    }

    @Bean
    ToolExecutionGateway toolExecutionGateway() {
        return new ToolExecutionGateway(new DefaultToolExecutionPolicy());
    }

    @Bean
    LocalCustomerTool localCustomerTool() {
        return new LocalCustomerTool();
    }

    @Bean
    ToolDefinition localCustomerDefinition() {
        return LocalToolCatalog.customerQuery();
    }

    @Bean
    ToolDefinition remoteCustomerDefinition() {
        return RemoteToolCatalog.customerQuery();
    }

    @Bean
    RemoteCustomerClient remoteCustomerClient(@Value("${sample.remote-base-url:http://127.0.0.1:19090}") String url) {
        return new RemoteCustomerClient(url);
    }

    @Bean
    RegisteredTool localRegisteredTool(LocalCustomerTool local) {
        return new RegisteredTool(LocalToolCatalog.customerQuery(),
                (args, ctx) -> local.queryCustomer((String) args.get("customerId")));
    }

    @Bean
    RegisteredTool remoteRegisteredTool(RemoteCustomerClient remote) {
        return new RegisteredTool(RemoteToolCatalog.customerQuery(),
                (args, ctx) -> remote.query((String) args.get("customerId")));
    }

    @Bean
    AgentChatService agentChatService(ChatClient.Builder builder, ToolExecutionGateway gateway,
            List<RegisteredTool> tools, ObjectMapper json) {
        return new AgentChatService(builder.build(), gateway, tools, json);
    }

}
