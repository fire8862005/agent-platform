package quick.start.boot.agentplatform.web;

import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;

/** Default HTTP answer; the execution trace remains server-side. */
public record AgentPublicAnswer(String answer, AnswerEvidenceStatus evidenceStatus, String notice, String executionId) {

    public static AgentPublicAnswer from(AgentClient.Answer result) {
        return new AgentPublicAnswer(result.answer(), result.evidenceStatus(), result.notice(), result.executionId());
    }

}
