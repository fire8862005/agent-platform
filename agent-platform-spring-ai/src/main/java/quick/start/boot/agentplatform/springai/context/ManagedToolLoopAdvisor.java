package quick.start.boot.agentplatform.springai.context;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import reactor.core.publisher.Flux;

/** 标记请求已通过平台安装的外层工具循环，保证上下文每轮重新装配。 */
final class ManagedToolLoopAdvisor implements CallAdvisor, StreamAdvisor {

    static final String CONTEXT_KEY = ManagedToolLoopAdvisor.class.getName();

    private static final int ORDER = ToolCallingAdvisor.DEFAULT_ORDER + 1;

    public String getName() {
        return getClass().getSimpleName();
    }

    public int getOrder() {
        return ORDER;
    }

    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        return chain.nextCall(mark(request));
    }

    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        return chain.nextStream(mark(request));
    }

    private ChatClientRequest mark(ChatClientRequest request) {
        return request.mutate().context(CONTEXT_KEY, Boolean.TRUE).build();
    }

}
