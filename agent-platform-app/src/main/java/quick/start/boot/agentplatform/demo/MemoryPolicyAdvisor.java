package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.core.EvidenceTrace;
import quick.start.boot.agentplatform.springai.AgentRequestContext;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import java.util.List;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

/** 会话示例显式选择在记忆保存前应用回答策略，不影响其他入口。 */
final class MemoryPolicyAdvisor implements CallAdvisor {

    private final EvidencePolicy policy;

    MemoryPolicyAdvisor(EvidencePolicy policy) {
        this.policy = policy;
    }

    @Override
    public String getName() {
        return "demoMemoryPolicy";
    }

    @Override
    public int getOrder() {
        return Advisor.DEFAULT_CHAT_MEMORY_PRECEDENCE_ORDER + 1;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        var execution = AgentRequestContext.from(request);
        var response = chain.nextCall(request);
        var generation = response.chatResponse() == null ? null : response.chatResponse().getResult();
        String text = generation == null ? null : generation.getOutput().getText();
        var trace = new EvidenceTrace();
        execution.evidence().forEach(trace::add);
        var result = policy.evaluate(text, trace, execution.executionId());
        execution.setAnswerOverride(result);
        if (result.evidenceStatus() != AnswerEvidenceStatus.BLOCKED) {
            return response;
        }
        return new ChatClientResponse(new ChatResponse(List.of(new Generation(new AssistantMessage(result.answer())))),
                response.context());
    }

}
