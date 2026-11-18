package quick.start.boot.agentplatform.demo;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.ToolEvidence;
import quick.start.boot.agentplatform.springai.AgentContentFormat;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.web.AgentSseEventMapper;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;
import quick.start.boot.agentplatform.web.defaultprotocol.DefaultAgentSseEventMapper;
import org.springframework.http.codec.ServerSentEvent;

/** 订票业务的交付适配；保留服务端证据，向用户只返回业务可读的失败提示。 */
public final class BookingSseEventMapper implements AgentSseEventMapper<AgentSsePayload> {

    private static final Logger log = LoggerFactory.getLogger(BookingSseEventMapper.class);

    private static final String FAILED_NOTICE = "订票请求未完成，当前方案以任务状态为准。";

    private final DefaultAgentSseEventMapper delegate = new DefaultAgentSseEventMapper();

    @Override
    public ServerSentEvent<AgentSsePayload> map(AgentStreamEvent event) {
        return delegate.map(event);
    }

    @Override
    public ServerSentEvent<AgentSsePayload> mapError(Throwable error, String executionId) {
        var failure = error instanceof AgentExecutionException executionError ? executionError : null;
        var id = failure == null ? executionId : failure.executionId();
        var notice = userNotice(failure == null ? List.of() : failure.evidence());
        var evidence = failure == null ? List.<EvidenceRecord>of() : failure.evidence();
        if (!evidence.isEmpty())
            log.debug("订票执行失败，保留原始证据 executionId={} evidence={}", id, evidence);
        return ServerSentEvent.builder(new AgentSsePayload(id, null, null, notice, AgentContentFormat.PLAIN_TEXT, null))
            .event("error")
            .build();
    }

    private static String userNotice(List<EvidenceRecord> evidence) {
        if (evidence.stream()
            .filter(ToolEvidence.class::isInstance)
            .map(ToolEvidence.class::cast)
            .map(ToolEvidence::result)
            .filter(Map.class::isInstance)
            .map(result -> ((Map<?, ?>) result).get("reason"))
            .filter(Objects::nonNull)
            .map(Object::toString)
            .anyMatch(reason -> reason.contains("模型提议格式无效")))
            return FAILED_NOTICE + "模型未按结构化补丁格式提交修改，请明确需要调整的日期、地点或预算。";
        return FAILED_NOTICE;
    }

}
