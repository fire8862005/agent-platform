package com.example.agentplatform.springai;

import com.example.agentplatform.core.EvidenceTrace;

/** 应用可声明子类 Bean，统一定制正常结束时的正文、证据状态和提示。 */
public class EvidencePolicy {

    public AgentChatService.Answer evaluate(String answer, EvidenceTrace trace, String executionId) {
        if (trace.hasSuccessfulEvidence()) {
            return new AgentChatService.Answer(answer, AnswerEvidenceStatus.TOOL_RESULT_AVAILABLE,
                    "有工具结果；模型摘要尚未逐项校验，请核对工具记录。", trace.snapshot(), executionId);
        }
        return new AgentChatService.Answer("本次没有取得工具查询结果，不能把模型生成内容当作企业数据。", AnswerEvidenceStatus.BLOCKED,
                "没有成功工具证据，原始模型回答已拦截。", trace.snapshot(), executionId);
    }

}
