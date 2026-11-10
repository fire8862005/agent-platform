package quick.start.boot.agentplatform.springai;

import java.util.function.Supplier;
import org.springframework.ai.chat.client.ChatClientResponse;

@FunctionalInterface
interface AgentChildInvoker {

    ChatClientResponse call(AgentRequestContext parent, AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle);

}
