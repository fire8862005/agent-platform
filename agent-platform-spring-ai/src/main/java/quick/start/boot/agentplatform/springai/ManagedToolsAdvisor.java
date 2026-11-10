package quick.start.boot.agentplatform.springai;

import java.util.List;
import java.util.Set;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import reactor.core.publisher.Flux;

/** 覆盖 Client 默认工具，避免已撤销工具或未装饰的回调绕过本轮 resolver。 */
final class ManagedToolsAdvisor implements CallAdvisor, StreamAdvisor {

    private final List<ToolCallback> tools;

    ManagedToolsAdvisor(ToolCallback[] tools) {
        this.tools = List.of(tools);
    }

    private ChatClientRequest prepare(ChatClientRequest request) {
        if (!(request.prompt().getOptions() instanceof ToolCallingChatOptions original)) {
            throw new IllegalStateException("managed chat requires ToolCallingChatOptions");
        }
        ToolCallingChatOptions options = original.copy();
        options.setToolCallbacks(tools);
        options.setToolNames(Set.of());
        if (options.getClass().getName().equals("org.springframework.ai.openai.OpenAiChatOptions")) {
            OpenAiPreparationOptions.clearNativeTools(options);
        }
        return request.mutate().prompt(new Prompt(request.prompt().getInstructions(), options)).build();
    }

    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        return chain.nextCall(prepare(request));
    }

    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        return chain.nextStream(prepare(request));
    }

    public String getName() {
        return getClass().getSimpleName();
    }

    public int getOrder() {
        return Integer.MIN_VALUE + 100;
    }

}
