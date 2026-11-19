package quick.start.boot.agentplatform.sample.context;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.ConcurrentModificationException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * 在 PostgreSQL 中暂存、验证和发布知识版本，并通过 pgvector 检索。
 * <p>
 * 暂存不改变生效版本。检索同时受租户、生效版本和文档可见性约束。
 */
final class PgKnowledgeLibrary {

    private static final String PUBLIC = "tenant";

    private final JdbcTemplate jdbc;

    private final TransactionTemplate transactions;

    private final PgVectorStore vectors;

    private final String embeddingProfile;

    private PgKnowledgeLibrary(DataSource dataSource, JdbcTemplate jdbc, PgVectorStore vectors,
            String embeddingProfile) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.vectors = vectors;
        this.embeddingProfile = embeddingProfile;
    }

    static PgKnowledgeLibrary open(DataSource dataSource, EmbeddingModel embeddings, int dimensions, String model) {
        required(model, "embedding model");
        if (dimensions <= 0) {
            throw new IllegalArgumentException("embedding dimensions must be positive");
        }
        var jdbc = new JdbcTemplate(dataSource);
        var vectors = PgVectorStore.builder(jdbc, embeddings)
            .dimensions(dimensions)
            .vectorTableName("sample_knowledge_vectors")
            .indexType(PgVectorStore.PgIndexType.NONE)
            .initializeSchema(true)
            .build();
        vectors.afterPropertiesSet();
        new ResourceDatabasePopulator(new ClassPathResource("knowledge-schema.sql")).execute(dataSource);
        return new PgKnowledgeLibrary(dataSource, jdbc, vectors, model + ":" + dimensions);
    }

    /**
     * 暂存并验证完整知识快照，不将其发布。向量写入与检索验证在同一事务内完成。
     * @param release 待暂存的租户和版本
     * @param sources 该版本的全部资料
     * @return 快照中的分块数，包括重复暂存同一快照时的分块数
     * @throws IOException 无法读取资料时抛出
     * @throws IllegalStateException 同一版本内容不一致或检索验证失败时抛出
     */
    int stage(Release release, List<Source> sources) throws IOException {
        List<PreparedSource> prepared = prepare(sources);
        String fingerprint = fingerprint(prepared);
        var documents = prepared.stream().flatMap(source -> source.documents(release).stream()).toList();
        transactions.executeWithoutResult(status -> {
            if (reserve(release, fingerprint)) {
                vectors.add(documents);
                prepared.forEach(source -> verify(release, source));
            }
        });
        return documents.size();
    }

    private boolean reserve(Release release, String fingerprint) {
        int inserted = jdbc.update(
                """
                        INSERT INTO sample_knowledge_release (tenant, version, fingerprint, embedding_profile) VALUES (?, ?, ?, ?)
                        ON CONFLICT (tenant, version) DO NOTHING
                        """,
                release.tenant(), release.version(), fingerprint, embeddingProfile);
        if (inserted == 1) {
            return true;
        }
        String previous = jdbc.queryForObject("""
                SELECT fingerprint FROM sample_knowledge_release WHERE tenant = ? AND version = ?
                """, String.class, release.tenant(), release.version());
        if (!fingerprint.equals(previous)) {
            throw new IllegalStateException("staged release is immutable; choose a new version");
        }
        return false;
    }

    /**
     * 将已验证的版本设为生效版本。
     * @param release 待发布的租户和版本
     * @param expectedVersion 预期的生效版本；首次发布传入 {@code null}
     * @throws ConcurrentModificationException 生效版本与预期不同且尚未切换到目标版本时抛出
     * @throws IllegalStateException 目标版本未暂存或向量化配置不匹配时抛出
     */
    void publish(Release release, String expectedVersion) {
        String tenant = release.tenant();
        String version = release.version();
        requireEmbeddingProfile(release);
        int changed = expectedVersion == null
                ? jdbc.update("INSERT INTO sample_knowledge_active VALUES (?, ?) ON CONFLICT (tenant) DO NOTHING",
                        tenant, version)
                : jdbc.update("UPDATE sample_knowledge_active SET version = ? WHERE tenant = ? AND version = ?",
                        version, tenant, expectedVersion);
        if (changed == 0 && !version.equals(activeVersion(tenant))) {
            throw new ConcurrentModificationException("active version changed; recheck before publishing");
        }
    }

    /**
     * 检索当前租户生效版本中对调用者可见的资料，不接受调用者指定版本。
     * @param reader 由应用提供的可信租户和主体身份
     * @param question 非空的检索问题
     * @return 相关资料；没有生效版本或未命中时返回空列表
     */
    List<Document> retrieve(Reader reader, String question) {
        required(question, "question");
        String version = activeVersion(reader.tenant());
        if (version == null) {
            return List.of();
        }
        var release = new Release(reader.tenant(), version);
        requireEmbeddingProfile(release);
        return search(release, audience(reader.subject()), question);
    }

    private String activeVersion(String tenant) {
        return jdbc
            .query("SELECT version FROM sample_knowledge_active WHERE tenant = ?", (rs, row) -> rs.getString(1), tenant)
            .stream()
            .findFirst()
            .orElse(null);
    }

    private void requireEmbeddingProfile(Release release) {
        String stored = jdbc.query("""
                SELECT embedding_profile FROM sample_knowledge_release WHERE tenant = ? AND version = ?
                """, (rs, row) -> rs.getString(1), release.tenant(), release.version())
            .stream()
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("release not staged: " + release.version()));
        if (!embeddingProfile.equals(stored)) {
            throw new IllegalStateException("embedding profile differs from the staged release");
        }
    }

    private void verify(Release release, PreparedSource source) {
        boolean found = search(release, source.audience(), source.probe()).stream()
            .anyMatch(hit -> source.id().equals(hit.getMetadata().get(KnowledgeIndex.SOURCE)));
        if (!found) {
            throw new IllegalStateException("retrieval probe failed for source: " + source.id());
        }
    }

    private List<Document> search(Release release, String audience, String question) {
        var filter = new FilterExpressionBuilder();
        var scope = filter.and(filter.eq("tenant_key", key(release.tenant())),
                filter.eq("version_key", key(release.version())));
        var tenantVisible = filter.eq("audience_key", key(PUBLIC));
        // pgvector 的过滤转换不会根据表达式树补括号；显式分组，防止 OR 绕过范围约束。
        var visibility = PUBLIC.equals(audience) ? tenantVisible
                : filter.group(filter.or(tenantVisible, filter.eq("audience_key", key(audience))));
        return VectorStoreDocumentRetriever.builder()
            .vectorStore(vectors)
            .topK(4)
            .similarityThreshold(0.35)
            .filterExpression(filter.and(scope, visibility).build())
            .build()
            .retrieve(new Query(question));
    }

    private static List<PreparedSource> prepare(List<Source> sources) throws IOException {
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("release needs at least one source");
        }
        var ids = new HashSet<String>();
        var result = new ArrayList<PreparedSource>();
        for (Source source : sources) {
            if (!ids.add(source.id())) {
                throw new IllegalArgumentException("duplicate knowledge source: " + source.id());
            }
            var chunks = KnowledgeFiles.read(source.path(), source.kind());
            if (chunks.isEmpty()) {
                throw new IllegalArgumentException("knowledge source has no chunks: " + source.id());
            }
            result.add(new PreparedSource(source.id(), audience(source.subject()), source.probe(), chunks));
        }
        return result.stream().sorted(java.util.Comparator.comparing(PreparedSource::id)).toList();
    }

    private String fingerprint(List<PreparedSource> sources) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(embeddingProfile.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            return HexFormat.of().formatHex(digest.digest(new ObjectMapper().writeValueAsBytes(sources)));
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String audience(String subject) {
        return subject == null ? PUBLIC : "subject:" + subject;
    }

    // PgVectorStore 会把过滤值写入 JSONPath，因此先将其编码为仅含安全 ASCII 字符的键。
    private static String key(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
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

    private record PreparedSource(String id, String audience, String probe, List<String> chunks) {
        List<Document> documents(Release release) {
            var metadata = Map.<String, Object>of("tenant_key", key(release.tenant()), "version_key",
                    key(release.version()), "version", release.version(), "audience_key", key(audience),
                    KnowledgeIndex.SOURCE, id);
            return chunks.stream().map(chunk -> new Document(chunk, metadata)).toList();
        }
    }

}
