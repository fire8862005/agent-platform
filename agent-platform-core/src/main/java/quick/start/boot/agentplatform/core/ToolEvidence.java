package quick.start.boot.agentplatform.core;

import java.time.Instant;
import java.util.Map;

public record ToolEvidence(String tool, String source, Map<String, Object> arguments, Object result,
        EvidenceRecord.Status status, Instant retrievedAt, long durationMs) implements EvidenceRecord {

    public static final String ERROR_FIELD = "error";

    public static final String CALLBACK_SOURCE = "TOOL_CALLBACK";

    @Override
    public Kind getKind() {
        return Kind.TOOL_RESULT;
    }

}
