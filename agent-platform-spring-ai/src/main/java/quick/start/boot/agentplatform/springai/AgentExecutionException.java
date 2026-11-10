package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.core.EvidenceRecord;
import java.util.List;

/** 携带执行 ID，让应用交付层返回可检索的错误，不公开底层异常消息。 */
public final class AgentExecutionException extends RuntimeException {

    private final String executionId;

    private final List<EvidenceRecord> evidence;

    public AgentExecutionException(String executionId, List<EvidenceRecord> evidence, Throwable cause) {
        super("Agent 执行失败", cause);
        this.executionId = executionId;
        this.evidence = List.copyOf(evidence);
    }

    public String executionId() {
        return executionId;
    }

    public List<EvidenceRecord> evidence() {
        return evidence;
    }

}
