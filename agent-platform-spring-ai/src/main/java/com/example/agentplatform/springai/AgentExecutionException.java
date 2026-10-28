package com.example.agentplatform.springai;

import com.example.agentplatform.core.ToolEvidence;
import java.util.List;

/** 携带执行 ID，让应用交付层返回可检索的错误，不公开底层异常消息。 */
public final class AgentExecutionException extends RuntimeException {

    private final String executionId;

    private final List<ToolEvidence> evidence;

    public AgentExecutionException(String executionId, List<ToolEvidence> evidence, Throwable cause) {
        super("Agent 执行失败", cause);
        this.executionId = executionId;
        this.evidence = List.copyOf(evidence);
    }

    public String executionId() {
        return executionId;
    }

    public List<ToolEvidence> evidence() {
        return evidence;
    }

}
