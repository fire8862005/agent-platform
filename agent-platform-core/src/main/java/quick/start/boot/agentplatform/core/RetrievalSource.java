package quick.start.boot.agentplatform.core;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/** 业务检索器返回的来源引用，不等价于工具执行结果或事实核验。 */
public record RetrievalSource(String retriever, String sourceId, String documentId, String chunkId,
        String knowledgeBaseId, Double score, Map<String, Object> metadata, EvidenceRecord.Status status,
        Instant retrievedAt, long durationMs) implements EvidenceRecord {

    public RetrievalSource {
        if (retriever == null || retriever.isBlank() || sourceId == null || sourceId.isBlank()) {
            throw new IllegalArgumentException("retriever 和 sourceId 不能为空");
        }
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(retrievedAt, "retrievedAt");
        if (durationMs < 0) {
            throw new IllegalArgumentException("durationMs 不能为负数");
        }
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }

    @Override
    public Kind getKind() {
        return Kind.RETRIEVAL_SOURCE;
    }

}
