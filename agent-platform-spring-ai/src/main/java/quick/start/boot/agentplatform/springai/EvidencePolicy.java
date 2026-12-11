package quick.start.boot.agentplatform.springai;

import java.util.Objects;
import quick.start.boot.agentplatform.core.EvidenceTrace;

/** 文本便捷入口的回答策略；默认标记来源，不拦截原始回答。 */
public class EvidencePolicy {

    public AgentClient.Answer evaluate(String answer, EvidenceTrace trace, String executionId) {
        if (trace.hasSuccessfulToolEvidence() && trace.hasRetrievalSources()) {
            return new AgentClient.Answer(answer, AnswerEvidenceStatus.MULTIPLE_SOURCE_TYPES,
                    "有工具结果和检索来源；模型摘要尚未逐项校验，请核对来源记录。", trace.snapshot(), executionId);
        }
        if (trace.hasSuccessfulToolEvidence()) {
            return new AgentClient.Answer(answer, AnswerEvidenceStatus.TOOL_RESULT_AVAILABLE,
                    "有工具结果；模型摘要尚未逐项校验，请核对工具记录。", trace.snapshot(), executionId);
        }
        if (trace.hasRetrievalSources()) {
            return new AgentClient.Answer(answer, AnswerEvidenceStatus.RETRIEVAL_SOURCE_AVAILABLE,
                    "有检索来源；模型摘要尚未逐项校验，请核对来源记录。", trace.snapshot(), executionId);
        }
        return new AgentClient.Answer(answer, AnswerEvidenceStatus.NO_SOURCE, "未记录成功工具或检索来源。", trace.snapshot(),
                executionId);
    }

    /** 处理 Advisor 提交的覆盖回答；默认沿用该覆盖结果，严格业务策略可覆写以防止绕过校验。 */
    public AgentClient.Answer evaluateOverride(AgentClient.Answer override, EvidenceTrace trace, String executionId) {
        return Objects.requireNonNull(override, "override");
    }

    public boolean allowStream(EvidenceTrace trace) {
        return true;
    }

}
