package com.example.agentplatform.springai;

import com.example.agentplatform.core.EvidenceTrace;

/** 文本便捷入口的回答策略；默认标记来源，不拦截原始回答。 */
public class EvidencePolicy {

    public AgentChatService.Answer evaluate(String answer, EvidenceTrace trace, String executionId) {
        if (trace.hasSuccessfulEvidence()) {
            return new AgentChatService.Answer(answer, AnswerEvidenceStatus.TOOL_RESULT_AVAILABLE,
                    "有工具结果；模型摘要尚未逐项校验，请核对工具记录。", trace.snapshot(), executionId);
        }
        return new AgentChatService.Answer(answer, AnswerEvidenceStatus.NO_TOOL_EVIDENCE, "未记录成功工具证据。",
                trace.snapshot(), executionId);
    }

    public boolean allowStream(EvidenceTrace trace) {
        return true;
    }

}
