package quick.start.boot.agentplatform.springai.rag;

import java.util.Objects;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import reactor.core.scheduler.Scheduler;

/** 编号 RAG 的内部适配器；仅用于核心校验器按类型识别编号入口，并将全部执行委托给单个原生 RAG Advisor。 */
final class CitedRagAdvisor implements BaseAdvisor {

    private final RetrievalAugmentationAdvisor delegate;

    CitedRagAdvisor(RetrievalAugmentationAdvisor delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    @Override
    public String getName() {
        return getClass().getSimpleName();
    }

    @Override
    public int getOrder() {
        return delegate.getOrder();
    }

    @Override
    public Scheduler getScheduler() {
        return delegate.getScheduler();
    }

    @Override
    public ChatClientRequest before(ChatClientRequest chatClientRequest, AdvisorChain advisorChain) {
        return delegate.before(chatClientRequest, advisorChain);
    }

    @Override
    public ChatClientResponse after(ChatClientResponse chatClientResponse, AdvisorChain advisorChain) {
        return delegate.after(chatClientResponse, advisorChain);
    }

}
