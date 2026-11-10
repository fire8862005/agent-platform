package quick.start.boot.agentplatform.web.defaultprotocol;

import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.springai.AgentClient;
import java.util.List;

/** 默认 SSE 的交付数据；事件阶段由 SSE event 字段明确表示。 */
public record AgentSsePayload(String executionId, String text, AgentClient.Answer result, String notice,
        List<EvidenceRecord> evidence) {
}
