package quick.start.boot.agentplatform.sample.context;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import quick.start.boot.agentplatform.knowledge.pgvector.KnowledgeReleaseRepository;
import quick.start.boot.agentplatform.knowledge.pgvector.PgVectorKnowledgeRepository;
import quick.start.boot.agentplatform.knowledge.pgvector.PgVectorKnowledgeSchema;

/**
 * 在 PostgreSQL 中暂存、验证和发布知识版本，并通过 pgvector 检索。
 * <p>
 * 负责本地文件读取与权威 DDL 初始化，版本不可变暂存、原子发布与租户/主体授权过滤委托给 {@link KnowledgeReleaseRepository}。
 */
final class PgKnowledgeLibrary {

    private static final String TABLE_PREFIX = "sample_knowledge";

    private static final int DEFAULT_TOP_K = 4;

    private static final double DEFAULT_SIMILARITY_THRESHOLD = 0.35;

    private final KnowledgeReleaseRepository repository;

    private PgKnowledgeLibrary(KnowledgeReleaseRepository repository) {
        this.repository = repository;
    }

    static PgKnowledgeLibrary open(DataSource dataSource, EmbeddingModel embeddings, int dimensions, String model) {
        return open(dataSource, embeddings, dimensions, model, PgVectorKnowledgeRepository.Options.DEFAULT_SCHEMA);
    }

    static PgKnowledgeLibrary open(DataSource dataSource, EmbeddingModel embeddings, int dimensions, String model,
            String schema) {
        Objects.requireNonNull(dataSource, "dataSource");
        Objects.requireNonNull(embeddings, "embeddings");
        required(model, "embedding model");
        if (dimensions <= 0) {
            throw new IllegalArgumentException("embedding dimensions must be positive");
        }
        String ddl = PgVectorKnowledgeSchema.renderSql(schema, TABLE_PREFIX, dimensions,
                PgVectorStore.PgIndexType.NONE);
        new ResourceDatabasePopulator(new ByteArrayResource(ddl.getBytes(StandardCharsets.UTF_8))).execute(dataSource);
        var options = new PgVectorKnowledgeRepository.Options(schema, TABLE_PREFIX, PgVectorStore.PgIndexType.NONE,
                DEFAULT_TOP_K, DEFAULT_SIMILARITY_THRESHOLD,
                PgVectorKnowledgeRepository.Options.DEFAULT_EMBEDDING_BATCH_SIZE,
                PgVectorKnowledgeRepository.Options.DEFAULT_MAX_CHUNKS_PER_RELEASE, 0, false,
                PgVectorKnowledgeRepository.Options.DEFAULT_TRANSACTION_TIMEOUT_SECONDS,
                PgVectorKnowledgeRepository.Options.DEFAULT_LOCK_TIMEOUT_MILLIS);
        return new PgKnowledgeLibrary(
                new PgVectorKnowledgeRepository(dataSource, embeddings, dimensions, model + ":" + dimensions, options));
    }

    /**
     * 暂存并验证完整知识快照，不将其发布。
     * @param release 待暂存的租户和版本
     * @param sources 该版本的全部资料
     * @return 快照中的分块数，包括重复暂存同一快照时的分块数
     * @throws IOException 无法读取资料时抛出
     * @throws IllegalStateException 同一版本内容不一致或检索验证失败时抛出
     */
    int stage(Release release, List<Source> sources) throws IOException {
        Objects.requireNonNull(release, "release");
        Objects.requireNonNull(sources, "sources");
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("release needs at least one source");
        }
        var knowledgeSources = new ArrayList<KnowledgeReleaseRepository.KnowledgeSource>(sources.size());
        for (Source source : sources) {
            Objects.requireNonNull(source, "source");
            List<String> chunks = KnowledgeFiles.read(source.path(), source.kind());
            if (chunks.isEmpty()) {
                throw new IllegalArgumentException("knowledge source has no chunks: " + source.id());
            }
            var repoChunks = chunks.stream()
                .map(text -> new KnowledgeReleaseRepository.KnowledgeChunk(text, null))
                .toList();
            knowledgeSources.add(new KnowledgeReleaseRepository.KnowledgeSource(source.id(), source.subject(),
                    source.probe(), repoChunks));
        }
        return repository
            .stage(new KnowledgeReleaseRepository.Release(release.tenant(), release.version()), knowledgeSources)
            .chunkCount();
    }

    /**
     * 将已验证的版本设为生效版本。
     * @param release 待发布的租户和版本
     * @param expectedVersion 预期的生效版本；首次发布传入 {@code null}
     */
    void publish(Release release, String expectedVersion) {
        Objects.requireNonNull(release, "release");
        repository.publish(new KnowledgeReleaseRepository.Release(release.tenant(), release.version()),
                expectedVersion);
    }

    /**
     * 检索当前租户生效版本中对调用者可见的资料，不接受调用者指定版本。
     * @param reader 由应用提供的可信租户和主体身份
     * @param question 非空的检索问题
     * @return 相关资料；没有生效版本或未命中时返回空列表
     */
    List<Document> retrieve(Reader reader, String question) {
        Objects.requireNonNull(reader, "reader");
        return repository.retrieve(new KnowledgeReleaseRepository.Reader(reader.tenant(), reader.subject()), question);
    }

    private static void required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    record Release(String tenant, String version) {

        Release {
            required(tenant, "tenant");
            required(version, "version");
        }

    }

    record Reader(String tenant, String subject) {

        Reader {
            required(tenant, "tenant");
            required(subject, "subject");
        }

    }

    record Source(String id, Path path, KnowledgeFiles.Kind kind, String subject, String probe) {

        Source {
            required(id, "source id");
            Objects.requireNonNull(path, "path");
            Objects.requireNonNull(kind, "kind");
            if (subject != null) {
                required(subject, "subject");
            }
            required(probe, "probe");
        }

    }

}
