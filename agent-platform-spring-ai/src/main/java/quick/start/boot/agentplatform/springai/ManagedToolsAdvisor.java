package quick.start.boot.agentplatform.springai;

import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.LinkedHashMap;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import reactor.core.publisher.Flux;

/** 覆盖 Client 默认工具，避免已撤销工具或未装饰的回调绕过本轮 resolver。 */
final class ManagedToolsAdvisor implements CallAdvisor, StreamAdvisor {

    private final List<ToolCallback> tools;

    private final Map<String, Object> toolContext;

    ManagedToolsAdvisor(ToolCallback[] tools, Map<String, Object> toolContext) {
        this.tools = List.of(tools);
        this.toolContext = Collections.unmodifiableMap(new LinkedHashMap<>(toolContext));
    }

    private ChatClientRequest prepare(ChatClientRequest request) {
        var options = toolOptions(request.prompt().getOptions());
        return request.mutate().prompt(new Prompt(request.prompt().getInstructions(), options)).build();
    }

    private ToolCallingChatOptions toolOptions(ChatOptions original) {
        if (original instanceof ToolCallingChatOptions toolOptions) {
            return toolOptions.mutate().toolCallbacks(tools).toolContext(toolContext).build();
        }
        return ToolCallingChatOptions.builder()
            .combineWith(original == null ? ChatOptions.builder() : original.mutate())
            .toolCallbacks(tools)
            .toolContext(toolContext)
            .build();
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
