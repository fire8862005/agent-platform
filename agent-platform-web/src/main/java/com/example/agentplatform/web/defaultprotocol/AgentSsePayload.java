package com.example.agentplatform.web.defaultprotocol;

import com.example.agentplatform.core.EvidenceRecord;
import com.example.agentplatform.springai.AgentChatService;
import java.util.List;

/** 默认 SSE 的交付数据；事件阶段由 SSE event 字段明确表示。 */
public record AgentSsePayload(String executionId, String text, AgentChatService.Answer result, String notice,
        List<EvidenceRecord> evidence) {
}
