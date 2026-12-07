package quick.start.boot.mdsassistant;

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
import quick.start.boot.agentplatform.springai.rag.StructuredChunker;

/**
 * MDS 知识库 PG/pgvector 薄门面：负责 `.docx` 解析、结构化分块与唯一权威 DDL 初始化， 版本暂存、发布、授权过滤与事务边界统一委托给
 * {@link KnowledgeReleaseRepository}。
 */
final class PgMdsKnowledgeStore implements MdsKnowledgeRetriever {

    private static final String TABLE_PREFIX = "mds_knowledge";

    private final KnowledgeReleaseRepository repository;

    private final Options options;

    private PgMdsKnowledgeStore(KnowledgeReleaseRepository repository, Options options) {
        this.repository = repository;
        this.options = options;
    }

    static PgMdsKnowledgeStore open(DataSource dataSource, EmbeddingModel embeddings, int dimensions, String model,
            Options options) {
        return open(dataSource, embeddings, dimensions, model, options,
                PgVectorKnowledgeRepository.Options.DEFAULT_SCHEMA);
    }

    static PgMdsKnowledgeStore open(DataSource dataSource, EmbeddingModel embeddings, int dimensions, String model,
            Options options, String schema) {
        Objects.requireNonNull(dataSource, "dataSource");
        Objects.requireNonNull(embeddings, "embeddings");
        Objects.requireNonNull(options, "options");
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("embedding model must not be blank");
        }
        if (dimensions <= 0) {
            throw new IllegalArgumentException("embedding dimensions must be positive");
        }
        String ddl = PgVectorKnowledgeSchema.renderSql(schema, TABLE_PREFIX, dimensions, options.indexType());
        new ResourceDatabasePopulator(new ByteArrayResource(ddl.getBytes(StandardCharsets.UTF_8))).execute(dataSource);
        var repoOptions = new PgVectorKnowledgeRepository.Options(schema, TABLE_PREFIX, options.indexType(),
                options.topK(), options.similarityThreshold(),
                PgVectorKnowledgeRepository.Options.DEFAULT_EMBEDDING_BATCH_SIZE,
                PgVectorKnowledgeRepository.Options.DEFAULT_MAX_CHUNKS_PER_RELEASE, options.hnswEfSearch(),
                options.relaxedIterativeScan(), PgVectorKnowledgeRepository.Options.DEFAULT_TRANSACTION_TIMEOUT_SECONDS,
                PgVectorKnowledgeRepository.Options.DEFAULT_LOCK_TIMEOUT_MILLIS);
        var repository = new PgVectorKnowledgeRepository(dataSource, embeddings, dimensions, model + ":" + dimensions,
                repoOptions);
        return new PgMdsKnowledgeStore(repository, options);
    }

    int stageDocx(Release release, List<DocxSource> sources) throws IOException {
        Objects.requireNonNull(release, "release");
        Objects.requireNonNull(sources, "sources");
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("release needs at least one source");
        }
        var chunker = StructuredChunker.builder()
            .maxTokens(options.chunkMaxTokens())
            .overlapTokens(options.chunkOverlapTokens())
            .build();
        var knowledgeSources = new ArrayList<KnowledgeReleaseRepository.KnowledgeSource>(sources.size());
        for (DocxSource source : sources) {
            Objects.requireNonNull(source, "source");
            DocxBlockParser.ParsedDocx parsed = DocxBlockParser.parse(source.path());
            List<StructuredChunker.Chunk> chunks = chunker.split(source.id(), parsed.blocks());
            if (chunks.isEmpty()) {
                throw new IllegalArgumentException("knowledge source has no chunks: " + source.id());
            }
            var repoChunks = chunks.stream().map(PgMdsKnowledgeStore::toKnowledgeChunk).toList();
            knowledgeSources.add(new KnowledgeReleaseRepository.KnowledgeSource(source.id(), source.subject(),
                    source.probe(), repoChunks));
        }
        return repository
            .stage(new KnowledgeReleaseRepository.Release(release.tenant(), release.version()), knowledgeSources)
            .chunkCount();
    }

    void publish(Release release, String expectedVersion) {
        Objects.requireNonNull(release, "release");
        repository.publish(new KnowledgeReleaseRepository.Release(release.tenant(), release.version()),
                expectedVersion);
    }

    @Override
    public List<Document> retrieve(Reader reader, String question) {
        Objects.requireNonNull(reader, "reader");
        return repository.retrieve(new KnowledgeReleaseRepository.Reader(reader.tenant(), reader.subject()), question);
    }

    private static KnowledgeReleaseRepository.KnowledgeChunk toKnowledgeChunk(StructuredChunker.Chunk chunk) {
        String headingPath = String.join(" > ", chunk.headingPath());
        return new KnowledgeReleaseRepository.KnowledgeChunk(chunk.content(),
                headingPath.isEmpty() ? null : headingPath);
    }

    record Release(String tenant, String version) {

        Release {
            if (tenant == null || tenant.isBlank()) {
                throw new IllegalArgumentException("tenant must not be blank");
            }
            if (version == null || version.isBlank()) {
                throw new IllegalArgumentException("version must not be blank");
            }
        }

    }

    record DocxSource(String id, Path path, String subject, String probe) {

        DocxSource {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("source id must not be blank");
            }
            Objects.requireNonNull(path, "path");
            if (subject != null && subject.isBlank()) {
                throw new IllegalArgumentException("subject must not be blank");
            }
            if (probe == null || probe.isBlank()) {
                throw new IllegalArgumentException("probe must not be blank");
            }
        }

    }

    record Options(PgVectorStore.PgIndexType indexType, int topK, double similarityThreshold, int chunkMaxTokens,
            int chunkOverlapTokens, int hnswEfSearch, boolean relaxedIterativeScan) {

        static Options defaults() {
            return new Options(PgVectorStore.PgIndexType.HNSW, 5, 0.35, 512, 64, 0, false);
        }

    }

}
