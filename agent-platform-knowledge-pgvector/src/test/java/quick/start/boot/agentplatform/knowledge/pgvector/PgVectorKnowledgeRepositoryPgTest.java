package quick.start.boot.agentplatform.knowledge.pgvector;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Base64;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.BatchingStrategy;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingOptions;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import quick.start.boot.agentplatform.knowledge.pgvector.KnowledgeReleaseRepository.KnowledgeChunk;
import quick.start.boot.agentplatform.knowledge.pgvector.KnowledgeReleaseRepository.KnowledgeSource;
import quick.start.boot.agentplatform.knowledge.pgvector.KnowledgeReleaseRepository.Reader;
import quick.start.boot.agentplatform.knowledge.pgvector.KnowledgeReleaseRepository.Release;
import quick.start.boot.agentplatform.knowledge.pgvector.PgVectorKnowledgeRepository.Options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "KNOWLEDGE_PG_TEST", matches = "true")
class PgVectorKnowledgeRepositoryPgTest {

    private static final String PREFIX_NONE = "repo_test_none";

    private static final String PREFIX_HNSW = "repo_test_hnsw";

    private static final int DIMS = 64;

    @BeforeAll
    static void initializeAuthoritativeSchemaOnce() {
        DataSource ds = testDataSource();
        executeRenderedSql(ds,
                PgVectorKnowledgeSchema.renderSql("public", PREFIX_NONE, DIMS, PgVectorStore.PgIndexType.NONE));
        executeRenderedSql(ds,
                PgVectorKnowledgeSchema.renderSql("public", PREFIX_HNSW, DIMS, PgVectorStore.PgIndexType.HNSW));
    }

    @Test
    void enforcesTransactionBoundaryReadCommittedBatchingAndMaxChunksOnHnsw() {
        DataSource rawDs = testDataSource();
        var observedIsolations = new CopyOnWriteArrayList<Integer>();
        DataSource observingDs = new DelegatingDataSource(rawDs) {
            @Override
            public Connection getConnection() throws java.sql.SQLException {
                Connection conn = super.getConnection();
                // 故意先将连接设为 REPEATABLE_READ，实证仓库事务显式切回 READ_COMMITTED
                conn.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                return (Connection) java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(),
                        new Class<?>[] { Connection.class }, (proxy, method, args) -> {
                            if ("setTransactionIsolation".equals(method.getName()) && args != null
                                    && args.length == 1) {
                                observedIsolations.add((Integer) args[0]);
                            }
                            return method.invoke(conn, args);
                        });
            }
        };

        var violations = new CopyOnWriteArrayList<String>();
        var batchSizes = new CopyOnWriteArrayList<Integer>();
        var modelCalls = new AtomicInteger();
        var delegate = new LexicalEmbeddingModel(DIMS);
        EmbeddingModel instrumented = new EmbeddingModel() {
            @Override
            public String getEmbeddingContent(Document document) {
                return "ctx:" + document.getText();
            }

            @Override
            public float[] embed(Document document) {
                recordBoundary("embed(Document)");
                return delegate.embed(getEmbeddingContent(document));
            }

            @Override
            public float[] embed(String text) {
                recordBoundary("embed(String)");
                return delegate.embed(text);
            }

            @Override
            public List<float[]> embed(List<Document> documents, EmbeddingOptions options,
                    BatchingStrategy batchingStrategy) {
                recordBoundary("embed(List<Document>)");
                batchSizes.add(documents.size());
                return delegate.embed(documents, options, batchingStrategy);
            }

            @Override
            public EmbeddingResponse call(EmbeddingRequest request) {
                recordBoundary("call");
                return delegate.call(request);
            }

            private void recordBoundary(String entry) {
                modelCalls.incrementAndGet();
                if (TransactionSynchronizationManager.isActualTransactionActive()) {
                    violations.add(entry + ":actualTx");
                }
                if (TransactionSynchronizationManager.isSynchronizationActive()) {
                    violations.add(entry + ":sync");
                }
                if (TransactionSynchronizationManager.hasResource(observingDs)) {
                    violations.add(entry + ":threadBound");
                }
            }
        };

        var options = new Options("public", PREFIX_HNSW, PgVectorStore.PgIndexType.HNSW, 5, 0.25, 8, 30, 64, true, 30,
                5000);
        var repo = new PgVectorKnowledgeRepository(observingDs, instrumented, DIMS, "lexical:64", options);

        // 超过 maxChunksPerRelease（30）时立即拒绝，0 次模型调用
        String tenant = UUID.randomUUID().toString();
        var tooManyChunks = new ArrayList<KnowledgeChunk>();
        for (int i = 0; i < 31; i++) {
            tooManyChunks.add(new KnowledgeChunk("equipment rule chunk " + i, "Equipment > Rules"));
        }
        assertThatThrownBy(() -> repo.stage(new Release(tenant, "v-too-big"),
                List.of(new KnowledgeSource("big", null, "equipment rule", tooManyChunks))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("limit");
        assertThat(modelCalls.get()).isZero();

        // 25 条切片按 batchSize=8 应切为 [8, 8, 8, 1]
        var chunks = new ArrayList<KnowledgeChunk>();
        for (int i = 0; i < 25; i++) {
            chunks.add(new KnowledgeChunk("equipment dispatch policy detail " + i, "Equipment > Dispatch",
                    Map.of("chapter", i, "flag", true)));
        }
        var release = new Release(tenant, "v1");
        var source = new KnowledgeSource("sdd-dispatch", null, "equipment dispatch policy", chunks);
        var staged = repo.stage(release, List.of(source));
        assertThat(staged.chunkCount()).isEqualTo(25);
        assertThat(staged.newlyStaged()).isTrue();
        assertThat(batchSizes).containsExactly(8, 8, 8, 1);
        assertThat(violations).isEmpty();
        assertThat(observedIsolations).contains(Connection.TRANSACTION_READ_COMMITTED);

        // 幂等重入：0 次模型调用
        int callsAfterStage = modelCalls.get();
        var repeated = repo.stage(release, List.of(source));
        assertThat(repeated.newlyStaged()).isFalse();
        assertThat(repeated.fingerprint()).isEqualTo(staged.fingerprint());
        assertThat(modelCalls.get()).isEqualTo(callsAfterStage);

        // 发布与 HNSW + SET LOCAL 检索，且业务 metadata 完好保留
        repo.publish(release, null);
        assertThat(repo.activeVersion(tenant)).contains("v1");
        List<Document> hits = repo.retrieve(new Reader(tenant, "alice"), "equipment dispatch policy");
        assertThat(hits).isNotEmpty();
        assertThat(hits.getFirst().getMetadata()).containsEntry("source", "sdd-dispatch")
            .containsEntry("version", "v1")
            .containsEntry("headingPath", "Equipment > Dispatch")
            .containsEntry("flag", true);
        assertThat(violations).isEmpty();

        // 拒绝外层 REQUIRED 事务与 SUPPORTS 同步作用域，且 0 次模型调用
        var txManager = new DataSourceTransactionManager(observingDs);
        var required = new TransactionTemplate(txManager);
        var supports = new TransactionTemplate(txManager);
        supports.setPropagationBehavior(TransactionDefinition.PROPAGATION_SUPPORTS);
        int callsBeforeOuter = modelCalls.get();
        required.executeWithoutResult(s -> {
            assertThatThrownBy(() -> repo.stage(new Release(tenant, "v2"), List.of(source)))
                .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> repo.publish(release, "v1")).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> repo.retrieve(new Reader(tenant, "alice"), "equipment"))
                .isInstanceOf(IllegalStateException.class);
        });
        supports.executeWithoutResult(s -> {
            assertThatThrownBy(() -> repo.stage(new Release(tenant, "v2"), List.of(source)))
                .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> repo.publish(release, "v1")).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> repo.retrieve(new Reader(tenant, "alice"), "equipment"))
                .isInstanceOf(IllegalStateException.class);
        });
        assertThat(modelCalls.get()).isEqualTo(callsBeforeOuter);
    }

    @Test
    void enforcesAuthorizationIsolationCasRollbackConcurrencyAndLockTimeout() throws Exception {
        DataSource ds = testDataSource();
        var options = new Options("public", PREFIX_NONE, PgVectorStore.PgIndexType.NONE, 5, 0.45, 16, 1000, 0, false,
                30, 5000);
        var repo = new PgVectorKnowledgeRepository(ds, new LexicalEmbeddingModel(DIMS), DIMS, "lexical:64", options);

        String tenantA = UUID.randomUUID().toString();
        String tenantB = UUID.randomUUID().toString();
        var v1 = new Release(tenantA, "v1");
        var v2 = new Release(tenantA, "v2");

        var publicSrc = new KnowledgeSource("public-guide", null, "alpha public handbook",
                List.of(new KnowledgeChunk("alpha public handbook guidelines", "Handbook")));
        var aliceSrc = new KnowledgeSource("alice-secret", "alice", "gamma confidential ledger",
                List.of(new KnowledgeChunk("gamma confidential ledger for alice", "Secret")));

        repo.stage(v1, List.of(publicSrc, aliceSrc));
        assertThat(repo.retrieve(new Reader(tenantA, "alice"), "alpha public handbook")).isEmpty();
        repo.publish(v1, null);

        // 权限隔离、OR 分组与 JSONPath 注入防护
        assertThat(repo.retrieve(new Reader(tenantA, "alice"), "gamma confidential ledger"))
            .anyMatch(d -> "alice-secret".equals(d.getMetadata().get("source")));
        assertThat(repo.retrieve(new Reader(tenantA, "bob"), "gamma confidential ledger"))
            .noneMatch(d -> "alice-secret".equals(d.getMetadata().get("source")));
        assertThat(repo.retrieve(new Reader(tenantA, "alice' || true"), "gamma confidential ledger"))
            .noneMatch(d -> "alice-secret".equals(d.getMetadata().get("source")));
        assertThat(repo.retrieve(new Reader(tenantB, "alice"), "alpha public handbook")).isEmpty();

        // 探针失败原子回滚，旧 active 不受影响，且可重试
        var badProbe = new KnowledgeSource("broken", null, "zzzz completely unrelated tokens",
                List.of(new KnowledgeChunk("alpha public handbook v2", null)));
        assertThatThrownBy(() -> repo.stage(v2, List.of(badProbe))).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("probe failed");
        assertThat(countReleaseRows(ds, PREFIX_NONE, tenantA, "v2")).isZero();
        assertThat(countVectorRows(ds, PREFIX_NONE, tenantA, "v2")).isZero();
        assertThat(repo.activeVersion(tenantA)).contains("v1");
        assertThatThrownBy(() -> repo.publish(v2, "v1")).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("not staged");

        var goodV2 = new KnowledgeSource("public-v2", null, "omega updated manual",
                List.of(new KnowledgeChunk("omega updated manual edition two", null)));
        repo.stage(v2, List.of(goodV2));
        // CAS 切版冲突与幂等重复发布
        assertThatThrownBy(() -> repo.publish(v2, "stale")).isInstanceOf(ConcurrentModificationException.class);
        repo.publish(v2, "v1");
        repo.publish(v2, "v1");
        assertThat(repo.activeVersion(tenantA)).contains("v2");

        // profile 不一致拒绝
        var otherProfileRepo = new PgVectorKnowledgeRepository(ds, new LexicalEmbeddingModel(DIMS), DIMS,
                "other-model:64", options);
        assertThatThrownBy(() -> otherProfileRepo.retrieve(new Reader(tenantA, "alice"), "omega"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("embedding profile");
        assertThatThrownBy(() -> otherProfileRepo.publish(v2, "v2")).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("embedding profile");

        // 并发同版本同指纹与异指纹
        verifyConcurrentStage(ds, options, tenantA);

        // 锁等待超时验证：外连接持有 release 唯一键锁时，短 lock_timeout 明确失败
        var shortLockOpts = new Options("public", PREFIX_NONE, PgVectorStore.PgIndexType.NONE, 5, 0.45, 16, 1000, 0,
                false, 30, 150);
        var shortLockRepo = new PgVectorKnowledgeRepository(ds, new LexicalEmbeddingModel(DIMS), DIMS, "lexical:64",
                shortLockOpts);
        var lockRelease = new Release(tenantA, "v-locked");
        try (Connection blocker = ds.getConnection()) {
            blocker.setAutoCommit(false);
            try (var ps = blocker.prepareStatement("INSERT INTO \"public\".\"" + PREFIX_NONE
                    + "_release\" (tenant, version, fingerprint, embedding_profile) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, lockRelease.tenant());
                ps.setString(2, lockRelease.version());
                ps.setString(3, "placeholder");
                ps.setString(4, "lexical:64");
                ps.executeUpdate();
            }
            assertThatThrownBy(() -> shortLockRepo.stage(lockRelease, List.of(goodV2)))
                .hasMessageContaining("lock timeout");
            blocker.rollback();
        }
    }

    private static void verifyConcurrentStage(DataSource ds, Options options, String tenant) throws Exception {
        var delegate = new LexicalEmbeddingModel(DIMS);
        var entered = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        EmbeddingModel barrierModel = new EmbeddingModel() {
            @Override
            public float[] embed(Document document) {
                return delegate.embed(document);
            }

            @Override
            public List<float[]> embed(List<Document> documents, EmbeddingOptions opts, BatchingStrategy strategy) {
                entered.countDown();
                try {
                    go.await(5, TimeUnit.SECONDS);
                }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return delegate.embed(documents, opts, strategy);
            }

            @Override
            public EmbeddingResponse call(EmbeddingRequest request) {
                return delegate.call(request);
            }
        };
        var raceRepo = new PgVectorKnowledgeRepository(ds, barrierModel, DIMS, "lexical:64", options);
        var sameRelease = new Release(tenant, "v-race-same");
        var src = new KnowledgeSource("race", null, "sigma concurrent snapshot",
                List.of(new KnowledgeChunk("sigma concurrent snapshot chunk 1", null),
                        new KnowledgeChunk("sigma concurrent snapshot chunk 2", null)));
        var pool = Executors.newFixedThreadPool(2);
        try {
            Future<KnowledgeReleaseRepository.StageResult> f1 = pool
                .submit(() -> raceRepo.stage(sameRelease, List.of(src)));
            Future<KnowledgeReleaseRepository.StageResult> f2 = pool
                .submit(() -> raceRepo.stage(sameRelease, List.of(src)));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            var r1 = f1.get(10, TimeUnit.SECONDS);
            var r2 = f2.get(10, TimeUnit.SECONDS);
            assertThat(List.of(r1.newlyStaged(), r2.newlyStaged())).containsExactlyInAnyOrder(true, false);
            assertThat(countVectorRows(ds, PREFIX_NONE, tenant, "v-race-same")).isEqualTo(2);
        }
        finally {
            pool.shutdownNow();
        }
    }

    private static void executeRenderedSql(DataSource dataSource, String sql) {
        new ResourceDatabasePopulator(new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8))).execute(dataSource);
    }

    private static DataSource testDataSource() {
        String url = System.getenv()
            .getOrDefault("KNOWLEDGE_PG_URL", "jdbc:postgresql://127.0.0.1:55432/context_rag_test");
        String user = System.getenv().getOrDefault("KNOWLEDGE_PG_USER", "context_rag");
        String pass = System.getenv().getOrDefault("KNOWLEDGE_PG_PASSWORD", "context_rag_local");
        return new DriverManagerDataSource(url, user, pass);
    }

    private static int countReleaseRows(DataSource ds, String prefix, String tenant, String version) {
        Integer count = new JdbcTemplate(ds).queryForObject(
                "SELECT count(*) FROM \"public\".\"" + prefix + "_release\" WHERE tenant = ? AND version = ?",
                Integer.class, tenant, version);
        return count == null ? 0 : count;
    }

    private static int countVectorRows(DataSource ds, String prefix, String tenant, String version) {
        String tenantKey = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(tenant.getBytes(StandardCharsets.UTF_8));
        String versionKey = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(version.getBytes(StandardCharsets.UTF_8));
        Integer count = new JdbcTemplate(ds).queryForObject(
                "SELECT count(*) FROM \"public\".\"" + prefix
                        + "_vectors\" WHERE metadata->>'tenant_key' = ? AND metadata->>'version_key' = ?",
                Integer.class, tenantKey, versionKey);
        return count == null ? 0 : count;
    }

    private static final class LexicalEmbeddingModel implements EmbeddingModel {

        private final int dimensions;

        private LexicalEmbeddingModel(int dimensions) {
            this.dimensions = dimensions;
        }

        @Override
        public float[] embed(Document document) {
            return vectorize(document.getText());
        }

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            List<Embedding> results = new ArrayList<>(request.getInstructions().size());
            for (int i = 0; i < request.getInstructions().size(); i++) {
                results.add(new Embedding(vectorize(request.getInstructions().get(i)), i));
            }
            return new EmbeddingResponse(results);
        }

        private float[] vectorize(String text) {
            float[] vec = new float[dimensions];
            if (text == null || text.isBlank()) {
                vec[0] = 1.0f;
                return vec;
            }
            for (String token : text.toLowerCase(Locale.ROOT).split("[^a-z0-9\\u4e00-\\u9fa5]+")) {
                if (!token.isEmpty()) {
                    vec[Math.floorMod(token.hashCode(), dimensions)] += 1.0f;
                }
            }
            double norm = 0.0;
            for (float v : vec) {
                norm += v * v;
            }
            if (norm > 0.0) {
                float inv = (float) (1.0 / Math.sqrt(norm));
                for (int i = 0; i < vec.length; i++) {
                    vec[i] *= inv;
                }
            }
            return vec;
        }

    }

}
