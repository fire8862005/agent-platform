package quick.start.boot.agentplatform.web;

import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;

/**
 * 默认的公开 HTTP 回答；执行轨迹留在服务端。
 */
public record AgentPublicAnswer(String answer, AnswerEvidenceStatus evidenceStatus, String notice, String executionId) {

    public static AgentPublicAnswer from(AgentClient.Answer result) {
        return new AgentPublicAnswer(result.answer(), result.evidenceStatus(), result.notice(), result.executionId());
    }

}
