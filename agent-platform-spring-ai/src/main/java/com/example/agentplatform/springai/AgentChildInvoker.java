package com.example.agentplatform.springai;

import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;

@FunctionalInterface
interface AgentChildInvoker {

    ChatClientResponse call(AgentRequestContext parent, String agentId, AgentToolRequest request,
            Consumer<ChatClient.ChatClientRequestSpec> configure,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle);

}
