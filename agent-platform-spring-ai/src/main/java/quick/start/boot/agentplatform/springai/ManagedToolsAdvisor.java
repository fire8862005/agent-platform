package quick.start.boot.agentplatform.springai;

import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.function.Consumer;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.core.Ordered;
import org.springframework.core.PriorityOrdered;
import reactor.core.publisher.Flux;

/**
 * 覆盖 Client 默认工具，避免已撤销工具或未装饰的回调绕过本轮 resolver。
 * <p>
 * 它以 {@link PriorityOrdered} 与 {@link Ordered#HIGHEST_PRECEDENCE} 位于实际链首，因此负责在任何下游
 * Advisor、记忆、检索、工具或模型执行前复核 Spring AI 最终生成的 Advisor 链（含自动注册的 ToolAdvisor）。
 */
final class ManagedToolsAdvisor implements CallAdvisor, StreamAdvisor, PriorityOrdered {

    private final List<ToolCallback> tools;

    private final Map<String, Object> toolContext;

    private final Consumer<List<Advisor>> chainValidator;

    ManagedToolsAdvisor(ToolCallback[] tools, Map<String, Object> toolContext, Consumer<List<Advisor>> chainValidator) {
        this.tools = List.of(tools);
        this.toolContext = Collections.unmodifiableMap(new LinkedHashMap<>(toolContext));
        this.chainValidator = Objects.requireNonNull(chainValidator, "chainValidator");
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
        validateActualChain(List.copyOf(chain.getCallAdvisors()));
        return chain.nextCall(prepare(request));
    }

    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        validateActualChain(List.copyOf(chain.getStreamAdvisors()));
        return chain.nextStream(prepare(request));
    }

    private void validateActualChain(List<Advisor> advisors) {
        if (advisors.isEmpty() || advisors.getFirst() != this) {
            throw new IllegalStateException("ManagedToolsAdvisor must run first in advisor chain");
        }
        chainValidator.accept(advisors);
    }

    public String getName() {
        return getClass().getSimpleName();
    }

    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

}
