package quick.start.boot.agentplatform.web.defaultprotocol;

import quick.start.boot.agentplatform.springai.AgentContentFormat;

/** 默认 SSE 的交付数据；事件阶段由 SSE event 字段明确表示。 */
public record AgentSsePayload(String executionId, String text, Result result, String notice, AgentContentFormat format,
        Interaction interaction, String code) {

    /** 仅包含可交付给调用方的回答和执行 ID；执行证据保留在服务端。 */
    public record Result(String answer, String executionId) {
    }

    public record Interaction(String id, String kind, String prompt) {
    }
}
