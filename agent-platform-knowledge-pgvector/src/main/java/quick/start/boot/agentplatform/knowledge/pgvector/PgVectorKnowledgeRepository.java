package quick.start.boot.agentplatform.knowledge.pgvector;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.BatchingStrategy;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingOptions;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 基于 PostgreSQL + pgvector 的版本化知识发布仓库实现。
 * <p>
 * 构造阶段不执行任何 SQL/DDL；所有远程向量计算均在数据库事务外完成，写库、探针校验与切版在仓库自有的 {@code READ_COMMITTED}
 * 短事务中执行，并拒绝已存在的外层事务或 Spring 事务同步作用域。
 */
public final class PgVectorKnowledgeRepository implements KnowledgeReleaseRepository {

    private static final String PUBLIC_AUDIENCE = "tenant";

    private static final String FINGERPRINT_PROTOCOL = "knowledge-release-fp-v2";

    private final DataSource dataSource;

    private final JdbcTemplate jdbc;

    private final TransactionTemplate writeTransactions;

    private final TransactionTemplate readTransactions;

    private final EmbeddingModel embeddingModel;

    private final int dimensions;

    private final String embeddingProfile;

    private final Options options;

    private final String vectorTableName;

    private final String releaseTable;

    private final String activeTable;

    public PgVectorKnowledgeRepository(DataSource dataSource, EmbeddingModel embeddingModel, int dimensions,
            String embeddingProfile, Options options) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.embeddingModel = Objects.requireNonNull(embeddingModel, "embeddingModel");
        if (dimensions <= 0) {
            throw new IllegalArgumentException("dimensions must be positive");
        }
        requireNonBlank(embeddingProfile, "embeddingProfile");
        this.options = Objects.requireNonNull(options, "options");
        this.dimensions = dimensions;
        this.embeddingProfile = embeddingProfile;
        this.jdbc = new JdbcTemplate(dataSource);
        var txManager = new DataSourceTransactionManager(dataSource);
        this.writeTransactions = transactionTemplate(txManager, false, options.transactionTimeoutSeconds());
        this.readTransactions = transactionTemplate(txManager, true, options.transactionTimeoutSeconds());
        this.vectorTableName = options.tablePrefix() + "_vectors";
        this.releaseTable = PgVectorKnowledgeSchema.quoteQualified(options.schemaName(),
                options.tablePrefix() + "_release");
        this.activeTable = PgVectorKnowledgeSchema.quoteQualified(options.schemaName(),
                options.tablePrefix() + "_active");
    }

    @Override
    public StageResult stage(Release release, List<KnowledgeSource> sources) {
        rejectExistingTransactionScope();
        Objects.requireNonNull(release, "release");
        Objects.requireNonNull(sources, "sources");
        List<KnowledgeSource> ordered = validateAndSortSources(sources);
        int totalChunks = countTotalChunks(ordered);
        if (totalChunks > options.maxChunksPerRelease()) {
            throw new IllegalArgumentException(
                    "release chunk count exceeds limit: " + totalChunks + " > " + options.maxChunksPerRelease());
        }
        String fingerprint = fingerprint(ordered);
        if (precheckExistingRelease(release, fingerprint)) {
            return new StageResult(totalChunks, false, fingerprint);
        }
        List<Document> documents = buildDocuments(release, ordered);
        Map<String, float[]> docVectors = embedDocuments(documents);
        Map<String, float[]> probeVectors = embedProbes(ordered);
        var cachedStore = cachedVectorStore(new PrecomputedEmbeddingModel(dimensions, docVectors, probeVectors));

        boolean newlyStaged = Boolean.TRUE.equals(writeTransactions.execute(status -> {
            applyLockTimeout();
            if (!reserveInTransaction(release, fingerprint)) {
                return false;
            }
            cachedStore.add(documents);
            applySessionTuning();
            for (KnowledgeSource source : ordered) {
                verifyProbe(cachedStore, release, source);
            }
            return true;
        }));
        return new StageResult(documents.size(), newlyStaged, fingerprint);
    }

    @Override
    public void publish(Release release, String expectedVersion) {
        rejectExistingTransactionScope();
        Objects.requireNonNull(release, "release");
        if (expectedVersion != null) {
            requireNonBlank(expectedVersion, "expectedVersion");
        }
        writeTransactions.executeWithoutResult(status -> {
            applyLockTimeout();
            requireStagedProfile(release);
            int changed = expectedVersion == null
                    ? jdbc.update(
                            "INSERT INTO " + activeTable
                                    + " (tenant, version) VALUES (?, ?) ON CONFLICT (tenant) DO NOTHING",
                            release.tenant(), release.version())
                    : jdbc.update("UPDATE " + activeTable + " SET version = ? WHERE tenant = ? AND version = ?",
                            release.version(), release.tenant(), expectedVersion);
            if (changed == 0 && !release.version().equals(findActiveVersion(release.tenant()))) {
                throw new ConcurrentModificationException("active version changed; recheck before publishing");
            }
        });
    }

    @Override
    public Optional<String> activeVersion(String tenant) {
        requireNonBlank(tenant, "tenant");
        return Optional.ofNullable(findActiveVersion(tenant));
    }

    @Override
    public List<Document> retrieve(Reader reader, String question) {
        rejectExistingTransactionScope();
        Objects.requireNonNull(reader, "reader");
        requireNonBlank(question, "question");
        ActiveRelease active = findActiveRelease(reader.tenant());
        if (active == null) {
            return List.of();
        }
        if (!embeddingProfile.equals(active.embeddingProfile())) {
            throw new IllegalStateException("embedding profile differs from the staged release");
        }
        float[] queryVector = embedText(question);
        var cachedStore = cachedVectorStore(
                new PrecomputedEmbeddingModel(dimensions, Map.of(), Map.of(question, queryVector)));
        var release = new Release(reader.tenant(), active.version());
        String audience = audience(reader.subject());
        List<Document> hits = readTransactions.execute(status -> {
            applySessionTuning();
            return similaritySearch(cachedStore, release, audience, question);
        });
        return hits == null ? List.of() : hits;
    }

    private Map<String, float[]> embedDocuments(List<Document> documents) {
        var vectorsById = new HashMap<String, float[]>(documents.size() * 2);
        BatchingStrategy singleBatch = List::of;
        int batchSize = options.embeddingBatchSize();
        for (int start = 0; start < documents.size(); start += batchSize) {
            int end = Math.min(start + batchSize, documents.size());
            List<Document> batch = documents.subList(start, end);
            List<float[]> vectors = embeddingModel.embed(batch, EmbeddingOptions.builder().build(), singleBatch);
            if (vectors == null || vectors.size() != batch.size()) {
                throw new IllegalStateException("embedding batch size mismatch: expected=" + batch.size() + ", actual="
                        + (vectors == null ? -1 : vectors.size()));
            }
            for (int i = 0; i < batch.size(); i++) {
                vectorsById.put(batch.get(i).getId(), verifyVector(vectors.get(i)));
            }
        }
        return Map.copyOf(vectorsById);
    }

    private Map<String, float[]> embedProbes(List<KnowledgeSource> sources) {
        var uniqueProbes = new LinkedHashSet<String>();
        for (KnowledgeSource source : sources) {
            uniqueProbes.add(source.probe());
        }
        var result = new LinkedHashMap<String, float[]>(uniqueProbes.size() * 2);
        for (String probe : uniqueProbes) {
            result.put(probe, embedText(probe));
        }
        return Map.copyOf(result);
    }

    private float[] embedText(String text) {
        return verifyVector(embeddingModel.embed(text));
    }

    private float[] verifyVector(float[] vector) {
        int actual = vector == null ? -1 : vector.length;
        if (actual != dimensions) {
            throw new IllegalStateException(
                    "embedding vector dimension mismatch: expected=" + dimensions + ", actual=" + actual);
        }
        return vector;
    }

    private PgVectorStore cachedVectorStore(PrecomputedEmbeddingModel cacheModel) {
        return PgVectorStore.builder(jdbc, cacheModel)
            .schemaName(options.schemaName())
            .vectorTableName(vectorTableName)
            .dimensions(dimensions)
            .indexType(options.indexType())
            .initializeSchema(false)
            .vectorTableValidationsEnabled(false)
            .build();
    }

    private void rejectExistingTransactionScope() {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.hasResource(dataSource)) {
            throw new IllegalStateException(
                    "knowledge repository manages its own transactions and rejects outer transaction scopes");
        }
    }

    private boolean precheckExistingRelease(Release release, String fingerprint) {
        StagedRow existing = findStagedRow(release);
        if (existing == null) {
            return false;
        }
        verifyMatchingRelease(existing, fingerprint);
        return true;
    }

    private boolean reserveInTransaction(Release release, String fingerprint) {
        int inserted = jdbc.update("INSERT INTO " + releaseTable
                + " (tenant, version, fingerprint, embedding_profile) VALUES (?, ?, ?, ?) ON CONFLICT (tenant, version) DO NOTHING",
                release.tenant(), release.version(), fingerprint, embeddingProfile);
        if (inserted == 1) {
            return true;
        }
        StagedRow existing = findStagedRow(release);
        if (existing == null) {
            throw new IllegalStateException("concurrent release disappeared unexpectedly: " + release.version());
        }
        verifyMatchingRelease(existing, fingerprint);
        return false;
    }

    private void verifyMatchingRelease(StagedRow existing, String fingerprint) {
        if (!embeddingProfile.equals(existing.embeddingProfile())) {
            throw new IllegalStateException("embedding profile differs from the staged release");
        }
        if (!fingerprint.equals(existing.fingerprint())) {
            throw new IllegalStateException("staged release is immutable; choose a new version");
        }
    }

    private void requireStagedProfile(Release release) {
        StagedRow existing = findStagedRow(release);
        if (existing == null) {
            throw new IllegalStateException("release not staged: " + release.version());
        }
        if (!embeddingProfile.equals(existing.embeddingProfile())) {
            throw new IllegalStateException("embedding profile differs from the staged release");
        }
    }

    private StagedRow findStagedRow(Release release) {
        return jdbc
            .query("SELECT fingerprint, embedding_profile FROM " + releaseTable + " WHERE tenant = ? AND version = ?",
                    (rs, row) -> new StagedRow(rs.getString(1), rs.getString(2)), release.tenant(), release.version())
            .stream()
            .findFirst()
            .orElse(null);
    }

    private String findActiveVersion(String tenant) {
        return jdbc
            .query("SELECT version FROM " + activeTable + " WHERE tenant = ?", (rs, row) -> rs.getString(1), tenant)
            .stream()
            .findFirst()
            .orElse(null);
    }

    private ActiveRelease findActiveRelease(String tenant) {
        return jdbc
            .query("SELECT a.version, r.embedding_profile FROM " + activeTable + " a JOIN " + releaseTable
                    + " r ON r.tenant = a.tenant AND r.version = a.version WHERE a.tenant = ?",
                    (rs, row) -> new ActiveRelease(rs.getString(1), rs.getString(2)), tenant)
            .stream()
            .findFirst()
            .orElse(null);
    }

    private void applyLockTimeout() {
        jdbc.execute("SET LOCAL lock_timeout = '" + options.lockTimeoutMillis() + "ms'");
    }

    private void applySessionTuning() {
        if (options.hnswEfSearch() > 0) {
            jdbc.execute("SET LOCAL hnsw.ef_search = " + options.hnswEfSearch());
        }
        if (options.relaxedIterativeScan()) {
            jdbc.execute("SET LOCAL hnsw.iterative_scan = relaxed_order");
        }
    }

    private void verifyProbe(PgVectorStore store, Release release, KnowledgeSource source) {
        boolean found = similaritySearch(store, release, audience(source.subject()), source.probe()).stream()
            .anyMatch(hit -> source.sourceId().equals(hit.getMetadata().get("source")));
        if (!found) {
            throw new IllegalStateException("retrieval probe failed for source: " + source.sourceId());
        }
    }

    private List<Document> similaritySearch(PgVectorStore store, Release release, String audience, String question) {
        SearchRequest request = SearchRequest.builder()
            .query(question)
            .topK(options.topK())
            .similarityThreshold(options.similarityThreshold())
            .filterExpression(buildAuthorizationFilter(release, audience))
            .build();
        List<Document> hits = store.similaritySearch(request);
        return hits == null ? List.of() : hits;
    }

    private static Filter.Expression buildAuthorizationFilter(Release release, String audience) {
        var filter = new FilterExpressionBuilder();
        var scope = filter.and(filter.eq("tenant_key", encodeKey(release.tenant())),
                filter.eq("version_key", encodeKey(release.version())));
        var tenantVisible = filter.eq("audience_key", encodeKey(PUBLIC_AUDIENCE));
        // pgvector 过滤转换不会自动加括号，显式 group 防止 OR 绕过租户与版本作用域。
        var visibility = PUBLIC_AUDIENCE.equals(audience) ? tenantVisible
                : filter.group(filter.or(tenantVisible, filter.eq("audience_key", encodeKey(audience))));
        return filter.and(scope, visibility).build();
    }

    private static List<KnowledgeSource> validateAndSortSources(List<KnowledgeSource> sources) {
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("release needs at least one source");
        }
        var ids = new HashSet<String>(sources.size() * 2);
        var copied = new ArrayList<KnowledgeSource>(sources.size());
        for (KnowledgeSource source : sources) {
            Objects.requireNonNull(source, "source");
            if (!ids.add(source.sourceId())) {
                throw new IllegalArgumentException("duplicate knowledge source: " + source.sourceId());
            }
            copied.add(source);
        }
        copied.sort(Comparator.comparing(KnowledgeSource::sourceId));
        return List.copyOf(copied);
    }

    private static int countTotalChunks(List<KnowledgeSource> sources) {
        int total = 0;
        for (KnowledgeSource source : sources) {
            total = Math.addExact(total, source.chunks().size());
        }
        return total;
    }

    private static List<Document> buildDocuments(Release release, List<KnowledgeSource> sources) {
        String tenantKey = encodeKey(release.tenant());
        String versionKey = encodeKey(release.version());
        var documents = new ArrayList<Document>();
        for (KnowledgeSource source : sources) {
            String audienceKey = encodeKey(audience(source.subject()));
            List<KnowledgeChunk> chunks = source.chunks();
            for (int i = 0; i < chunks.size(); i++) {
                KnowledgeChunk chunk = chunks.get(i);
                var metadata = new LinkedHashMap<String, Object>(chunk.metadata());
                metadata.put("tenant_key", tenantKey);
                metadata.put("version_key", versionKey);
                metadata.put("version", release.version());
                metadata.put("audience_key", audienceKey);
                metadata.put("source", source.sourceId());
                metadata.put("chunk_index", i);
                if (chunk.headingPath() != null) {
                    metadata.put("headingPath", chunk.headingPath());
                }
                documents.add(new Document(UUID.randomUUID().toString(), chunk.content(), Map.copyOf(metadata)));
            }
        }
        return List.copyOf(documents);
    }

    String fingerprint(List<KnowledgeSource> orderedSources) {
        try {
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            writeLengthPrefixed(out, FINGERPRINT_PROTOCOL);
            writeLengthPrefixed(out, embeddingProfile);
            out.writeInt(orderedSources.size());
            for (KnowledgeSource source : orderedSources) {
                writeLengthPrefixed(out, source.sourceId());
                writeLengthPrefixed(out, audience(source.subject()));
                writeLengthPrefixed(out, source.probe());
                out.writeInt(source.chunks().size());
                for (KnowledgeChunk chunk : source.chunks()) {
                    writeChunkFingerprint(out, chunk);
                }
            }
            out.flush();
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes.toByteArray()));
        }
        catch (NoSuchAlgorithmException | IOException error) {
            throw new IllegalStateException(error);
        }
    }

    private static void writeChunkFingerprint(DataOutputStream out, KnowledgeChunk chunk) throws IOException {
        writeLengthPrefixed(out, chunk.content());
        out.writeBoolean(chunk.headingPath() != null);
        if (chunk.headingPath() != null) {
            writeLengthPrefixed(out, chunk.headingPath());
        }
        List<Map.Entry<String, Object>> entries = chunk.metadata()
            .entrySet()
            .stream()
            .sorted(Map.Entry.comparingByKey())
            .toList();
        out.writeInt(entries.size());
        for (Map.Entry<String, Object> entry : entries) {
            writeLengthPrefixed(out, entry.getKey());
            writeScalarFingerprint(out, entry.getValue());
        }
    }

    private static void writeScalarFingerprint(DataOutputStream out, Object value) throws IOException {
        if (value instanceof String s) {
            out.writeByte('S');
            writeLengthPrefixed(out, s);
        }
        else if (value instanceof Boolean b) {
            out.writeByte('B');
            out.writeBoolean(b);
        }
        else if (value instanceof Integer i) {
            out.writeByte('I');
            out.writeInt(i);
        }
        else if (value instanceof Long l) {
            out.writeByte('L');
            out.writeLong(l);
        }
        else if (value instanceof Double d) {
            out.writeByte('D');
            out.writeLong(Double.doubleToLongBits(d == 0.0 ? 0.0 : d));
        }
        else {
            throw new IllegalStateException("unsupported scalar value: " + value.getClass().getName());
        }
    }

    private static void writeLengthPrefixed(DataOutputStream out, String value) throws IOException {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(encoded.length);
        out.write(encoded);
    }

    private static TransactionTemplate transactionTemplate(DataSourceTransactionManager txManager, boolean readOnly,
            int timeoutSeconds) {
        var template = new TransactionTemplate(txManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        template.setReadOnly(readOnly);
        template.setTimeout(timeoutSeconds);
        return template;
    }

    private static String audience(String subject) {
        return subject == null ? PUBLIC_AUDIENCE : "subject:" + subject;
    }

    private static String encodeKey(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    public record Options(String schemaName, String tablePrefix, PgVectorStore.PgIndexType indexType, int topK,
            double similarityThreshold, int embeddingBatchSize, int maxChunksPerRelease, int hnswEfSearch,
            boolean relaxedIterativeScan, int transactionTimeoutSeconds, int lockTimeoutMillis) {

        public static final String DEFAULT_SCHEMA = "public";

        public static final String DEFAULT_TABLE_PREFIX = "agent_knowledge";

        public static final int DEFAULT_EMBEDDING_BATCH_SIZE = 16;

        public static final int DEFAULT_MAX_CHUNKS_PER_RELEASE = 10_000;

        public static final int DEFAULT_TRANSACTION_TIMEOUT_SECONDS = 30;

        public static final int DEFAULT_LOCK_TIMEOUT_MILLIS = 5_000;

        public Options {
            PgVectorKnowledgeSchema.validateIdentifier(schemaName, "schemaName");
            PgVectorKnowledgeSchema.validateIdentifier(tablePrefix, "tablePrefix");
            PgVectorKnowledgeSchema.validateIndexType(indexType);
            if (topK <= 0) {
                throw new IllegalArgumentException("topK must be positive");
            }
            if (!Double.isFinite(similarityThreshold) || similarityThreshold < 0.0 || similarityThreshold > 1.0) {
                throw new IllegalArgumentException("similarityThreshold must be finite and in [0.0, 1.0]");
            }
            if (embeddingBatchSize <= 0) {
                throw new IllegalArgumentException("embeddingBatchSize must be positive");
            }
            if (maxChunksPerRelease <= 0) {
                throw new IllegalArgumentException("maxChunksPerRelease must be positive");
            }
            validateHnswEfSearch(hnswEfSearch);
            if (transactionTimeoutSeconds <= 0) {
                throw new IllegalArgumentException("transactionTimeoutSeconds must be positive");
            }
            if (lockTimeoutMillis <= 0) {
                throw new IllegalArgumentException("lockTimeoutMillis must be positive");
            }
        }

        private static void validateHnswEfSearch(int hnswEfSearch) {
            if (hnswEfSearch < 0 || hnswEfSearch > 1000) {
                throw new IllegalArgumentException("hnswEfSearch must be in [0, 1000]");
            }
        }

        public static Options defaults() {
            return new Options(DEFAULT_SCHEMA, DEFAULT_TABLE_PREFIX, PgVectorStore.PgIndexType.HNSW, 5, 0.35,
                    DEFAULT_EMBEDDING_BATCH_SIZE, DEFAULT_MAX_CHUNKS_PER_RELEASE, 0, false,
                    DEFAULT_TRANSACTION_TIMEOUT_SECONDS, DEFAULT_LOCK_TIMEOUT_MILLIS);
        }

    }

    private record StagedRow(String fingerprint, String embeddingProfile) {
    }

    private record ActiveRelease(String version, String embeddingProfile) {
    }

    private static final class PrecomputedEmbeddingModel implements EmbeddingModel {

        private final int dimensions;

        private final Map<String, float[]> documentVectors;

        private final Map<String, float[]> textVectors;

        private PrecomputedEmbeddingModel(int dimensions, Map<String, float[]> documentVectors,
                Map<String, float[]> textVectors) {
            this.dimensions = dimensions;
            this.documentVectors = documentVectors;
            this.textVectors = textVectors;
        }

        @Override
        public int dimensions() {
            return dimensions;
        }

        @Override
        public float[] embed(String text) {
            float[] vector = textVectors.get(text);
            if (vector == null) {
                throw new IllegalStateException("missing precomputed vector for text");
            }
            return vector;
        }

        @Override
        public List<float[]> embed(List<Document> documents, EmbeddingOptions options,
                BatchingStrategy batchingStrategy) {
            var result = new ArrayList<float[]>(documents.size());
            for (Document document : documents) {
                float[] vector = documentVectors.get(document.getId());
                if (vector == null) {
                    throw new IllegalStateException("missing precomputed vector for document id: " + document.getId());
                }
                result.add(vector);
            }
            return result;
        }

        @Override
        public float[] embed(Document document) {
            throw new IllegalStateException("unexpected uncached embed(Document) call inside database transaction");
        }

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            throw new IllegalStateException("unexpected uncached call(EmbeddingRequest) inside database transaction");
        }

    }

}
