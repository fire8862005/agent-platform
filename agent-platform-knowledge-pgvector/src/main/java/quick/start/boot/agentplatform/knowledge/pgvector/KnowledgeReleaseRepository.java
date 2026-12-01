package quick.start.boot.agentplatform.knowledge.pgvector;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.ai.document.Document;

/**
 * 面向版本化知识发布与租户/主体授权检索的仓库接口。
 */
public interface KnowledgeReleaseRepository {

    /**
     * 系统治理保留元数据键；业务切片元数据禁止使用或覆盖。
     */
    Set<String> RESERVED_METADATA_KEYS = Set.of("tenant", "tenant_key", "version", "version_key", "audience",
            "audience_key", "source", "headingPath", "embeddingProfile", "embedding_profile", "chunk_index");

    StageResult stage(Release release, List<KnowledgeSource> sources);

    void publish(Release release, String expectedVersion);

    Optional<String> activeVersion(String tenant);

    List<Document> retrieve(Reader reader, String question);

    record Release(String tenant, String version) {

        public Release {
            requireNonBlank(tenant, "tenant");
            requireNonBlank(version, "version");
        }

    }

    record Reader(String tenant, String subject) {

        public Reader {
            requireNonBlank(tenant, "tenant");
            requireNonBlank(subject, "subject");
        }

    }

    record KnowledgeSource(String sourceId, String subject, String probe, List<KnowledgeChunk> chunks) {

        public KnowledgeSource {
            requireNonBlank(sourceId, "sourceId");
            if (subject != null) {
                requireNonBlank(subject, "subject");
            }
            requireNonBlank(probe, "probe");
            Objects.requireNonNull(chunks, "chunks");
            if (chunks.isEmpty()) {
                throw new IllegalArgumentException("knowledge source has no chunks: " + sourceId);
            }
            chunks = List.copyOf(chunks);
        }

    }

    record KnowledgeChunk(String content, String headingPath, Map<String, Object> metadata) {

        public KnowledgeChunk(String content, String headingPath) {
            this(content, headingPath, Map.of());
        }

        public KnowledgeChunk {
            requireNonBlank(content, "content");
            if (headingPath != null) {
                requireNonBlank(headingPath, "headingPath");
            }
            metadata = copyScalarMetadata(metadata);
        }

    }

    record StageResult(int chunkCount, boolean newlyStaged, String fingerprint) {

        public StageResult {
            if (chunkCount <= 0) {
                throw new IllegalArgumentException("chunkCount must be positive");
            }
            requireNonBlank(fingerprint, "fingerprint");
        }

    }

    private static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    private static Map<String, Object> copyScalarMetadata(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        var copy = new LinkedHashMap<String, Object>(source.size() * 2);
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("metadata key must not be blank");
            }
            if (RESERVED_METADATA_KEYS.contains(key)) {
                throw new IllegalArgumentException("metadata key is reserved: " + key);
            }
            Object value = entry.getValue();
            if (value == null) {
                throw new IllegalArgumentException("metadata value must not be null for key: " + key);
            }
            copy.put(key, validateScalar(key, value));
        }
        return Map.copyOf(copy);
    }

    private static Object validateScalar(String key, Object value) {
        if (value instanceof String || value instanceof Boolean || value instanceof Integer || value instanceof Long) {
            return value;
        }
        if (value instanceof Double d) {
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("metadata double must be finite for key: " + key);
            }
            return d == 0.0 ? 0.0 : d;
        }
        throw new IllegalArgumentException(
                "unsupported metadata value type for key " + key + ": " + value.getClass().getName());
    }

}
