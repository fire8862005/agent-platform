package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.core.EvidenceTrace;

/** 文本入口的可选来源门禁：要求至少一条成功工具或检索来源，不做逐项事实核验，也不作用于原生响应或结构化入口。 */
public final class StrictEvidencePolicy extends EvidencePolicy {

    @Override
    public AgentClient.Answer evaluate(String answer, EvidenceTrace trace, String executionId) {
        if (trace.hasAnySuccessfulEvidence()) {
            return super.evaluate(answer, trace, executionId);
        }
        return new AgentClient.Answer("本次没有取得工具查询结果或检索来源，不能把模型生成内容当作企业数据。", AnswerEvidenceStatus.BLOCKED,
                "没有成功工具或检索来源，原始模型回答已拦截。", trace.snapshot(), executionId);
    }

    @Override
    public boolean allowStream(EvidenceTrace trace) {
        return trace.hasAnySuccessfulEvidence();
    }

}
