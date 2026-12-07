package quick.start.boot.agentplatform.demo;

import java.util.List;
import java.util.Map;
import quick.start.boot.agentplatform.state.TaskStatePatchProposalValidator.RejectionCode;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.ToolEvidence;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.state.TaskRunLifecycle.StaleInteractionException;
import quick.start.boot.agentplatform.web.AgentPublicError;
import quick.start.boot.agentplatform.web.AgentSseEventMapper;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;
import quick.start.boot.agentplatform.web.defaultprotocol.DefaultAgentSseEventMapper;
import org.springframework.http.codec.ServerSentEvent;

/** 订票业务的交付适配；保留服务端证据，向用户只返回业务可读的失败提示。 */
public final class BookingSseEventMapper implements AgentSseEventMapper<AgentSsePayload> {

    private static final String FAILED_NOTICE = "订票请求未完成，当前方案以任务状态为准。";

    private final DefaultAgentSseEventMapper delegate = new DefaultAgentSseEventMapper();

    @Override
    public ServerSentEvent<AgentSsePayload> map(AgentStreamEvent event) {
        return delegate.map(event);
    }

    @Override
    public ServerSentEvent<AgentSsePayload> mapError(Throwable error, String executionId) {
        if (error instanceof StaleInteractionException) {
            return DefaultAgentSseEventMapper
                .errorEvent(new AgentPublicError("INTERACTION_STALE", "任务已更新，消息未提交。请核对当前方案。", executionId));
        }
        var publicError = AgentPublicError.from(error, executionId);
        if (!AgentPublicError.EXECUTION_FAILED.equals(publicError.code()))
            return DefaultAgentSseEventMapper.errorEvent(publicError);
        var evidence = error instanceof AgentExecutionException failure ? failure.evidence()
                : List.<EvidenceRecord>of();
        return DefaultAgentSseEventMapper
            .errorEvent(new AgentPublicError(publicError.code(), userNotice(evidence), publicError.executionId()));
    }

    private static String userNotice(List<EvidenceRecord> evidence) {
        if (evidence.stream()
            .filter(ToolEvidence.class::isInstance)
            .map(ToolEvidence.class::cast)
            .map(ToolEvidence::result)
            .filter(Map.class::isInstance)
            .filter(result -> "rejected".equals(((Map<?, ?>) result).get("status")))
            .anyMatch(result -> RejectionCode.INVALID_PROPOSAL.name().equals(((Map<?, ?>) result).get("code"))))
            return FAILED_NOTICE + "模型未按结构化补丁格式提交修改，请明确需要调整的日期、地点或预算。";
        return FAILED_NOTICE;
    }

}
