package com.example.agentplatform.springai;

import com.example.agentplatform.core.EvidenceTrace;

/** 企业数据必须来自工具的可选策略，不作用于通用原生执行入口。 */
public final class StrictEvidencePolicy extends EvidencePolicy {

    @Override
    public AgentChatService.Answer evaluate(String answer, EvidenceTrace trace, String executionId) {
        if (trace.hasAnySuccessfulEvidence()) {
            return super.evaluate(answer, trace, executionId);
        }
        return new AgentChatService.Answer("本次没有取得工具查询结果或检索来源，不能把模型生成内容当作企业数据。", AnswerEvidenceStatus.BLOCKED,
                "没有成功工具或检索来源，原始模型回答已拦截。", trace.snapshot(), executionId);
    }

    @Override
    public boolean allowStream(EvidenceTrace trace) {
        return trace.hasAnySuccessfulEvidence();
    }

}
