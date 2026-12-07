package quick.start.boot.mdsassistant;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.BatchingStrategy;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingOptions;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "MDS_KNOWLEDGE_PG_TEST", matches = "true")
class PgMdsKnowledgeStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void publishedKnowledgeSurvivesReopenWithoutOriginalFile() throws Exception {
        var dataSource = testDataSource();
        var options = new PgMdsKnowledgeStore.Options(PgVectorStore.PgIndexType.HNSW, 5, 0.2, 512, 64, 100, true);
        var writer = PgMdsKnowledgeStore.open(dataSource, new DeterministicEmbeddingModel(64), 64, "persistent",
                options);
        String tenant = UUID.randomUUID().toString();
        var release = new PgMdsKnowledgeStore.Release(tenant, "v1");
        Path sourceFile = DocxBlockParserTest.writeSyntheticSddDocx(tempDir.resolve("persistent.docx"));
        var source = new PgMdsKnowledgeStore.DocxSource("persistent-sdd", sourceFile, null, "Equipment 异常处理");
        int chunks = writer.stageDocx(release, List.of(source));
        writer.publish(release, null);
        java.nio.file.Files.delete(sourceFile);

        var reader = PgMdsKnowledgeStore.open(testDataSource(), new DeterministicEmbeddingModel(64), 64, "persistent",
                options);
        MdsKnowledgeConfiguration.bootstrap(reader, "", "", "", "", "", "", "");
        var hits = reader.retrieve(new MdsKnowledgeRetriever.Reader(tenant, "alice"), "Equipment 异常处理");
        assertThat(hits).isNotEmpty().allMatch(d -> "persistent-sdd".equals(d.getMetadata().get("source")));
        assertThat(countVectorRows(dataSource, tenant, "v1")).isEqualTo(chunks);
        assertThat(reader.retrieve(new MdsKnowledgeRetriever.Reader(tenant + "-other", "alice"), "Equipment 异常处理"))
            .isEmpty();
        reader.publish(release, null);
        assertThat(countVectorRows(dataSource, tenant, "v1")).isEqualTo(chunks);
    }

    @Test
    void stagesPublishesAndIsolatesDocxKnowledgeInPgVector() throws Exception {
        String tenant = UUID.randomUUID().toString();
        var readerAlice = new MdsKnowledgeRetriever.Reader(tenant, "alice");
        var readerBob = new MdsKnowledgeRetriever.Reader(tenant, "bob");
        var release = new PgMdsKnowledgeStore.Release(tenant, "v1");
        var store = openStore(new DeterministicEmbeddingModel(64),
                new PgMdsKnowledgeStore.Options(PgVectorStore.PgIndexType.NONE, 5, 0.2, 512, 64, 0, false));

        Path sddDoc = DocxBlockParserTest.writeSyntheticSddDocx(tempDir.resolve("sdd.docx"));
        var publicSource = new PgMdsKnowledgeStore.DocxSource("mes-sdd-v2.4", sddDoc, null, "Equipment 异常处理");
        var privateSource = new PgMdsKnowledgeStore.DocxSource("alice-notes", sddDoc, "alice", "Capability 异常处理");

        int chunkCount = store.stageDocx(release, List.of(publicSource, privateSource));
        assertThat(chunkCount).isGreaterThan(0);
        assertThat(store.retrieve(readerAlice, "Equipment 异常处理")).isEmpty();

        store.publish(release, null);

        var aliceHits = store.retrieve(readerAlice, "Equipment 异常处理");
        assertThat(aliceHits).isNotEmpty();
        assertThat(aliceHits).anyMatch(d -> "Equipment > 异常处理".equals(d.getMetadata().get("headingPath")));

        var bobPrivateCheck = store.retrieve(readerBob, "Capability 异常处理");
        assertThat(bobPrivateCheck).noneMatch(d -> "alice-notes".equals(d.getMetadata().get("source")));

        assertThat(store.retrieve(new MdsKnowledgeRetriever.Reader(tenant, "alice' || true"), "Capability 异常处理"))
            .noneMatch(d -> "alice-notes".equals(d.getMetadata().get("source")));

        assertThatThrownBy(() -> store.stageDocx(release, List.of(publicSource)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("immutable");
    }

    @Test
    void computesEmbeddingsOutsideTransactionsAndRejectsOuterTransactionScopes() throws Exception {
        DataSource dataSource = testDataSource();
        var violations = new CopyOnWriteArrayList<String>();
        var modelCalls = new AtomicInteger();
        var delegate = new DeterministicEmbeddingModel(64);
        EmbeddingModel checkingModel = new EmbeddingModel() {
            @Override
            public float[] embed(Document document) {
                recordBoundary("embed(Document)");
                return delegate.embed(document);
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
                    violations.add(entry + ":actualTxActive");
                }
                if (TransactionSynchronizationManager.isSynchronizationActive()) {
                    violations.add(entry + ":syncActive");
                }
                if (TransactionSynchronizationManager.hasResource(dataSource)) {
                    violations.add(entry + ":threadBoundConnection");
                }
            }
        };

        var options = new PgMdsKnowledgeStore.Options(PgVectorStore.PgIndexType.HNSW, 5, 0.2, 512, 64, 64, true);
        var store = PgMdsKnowledgeStore.open(dataSource, checkingModel, 64, "deterministic-hnsw", options);
        String tenant = UUID.randomUUID().toString();
        var release = new PgMdsKnowledgeStore.Release(tenant, "v1");
        var reader = new MdsKnowledgeRetriever.Reader(tenant, "alice");
        Path sddDoc = DocxBlockParserTest.writeSyntheticSddDocx(tempDir.resolve("tx-boundary.docx"));
        var source = new PgMdsKnowledgeStore.DocxSource("mes-sdd", sddDoc, null, "Equipment 异常处理");

        int staged = store.stageDocx(release, List.of(source));
        assertThat(staged).isGreaterThan(0);
        assertThat(violations).isEmpty();
        int callsAfterFirstStage = modelCalls.get();
        assertThat(callsAfterFirstStage).isGreaterThan(0);

        // 幂等重入在预检阶段即返回，0 次模型调用
        assertThat(store.stageDocx(release, List.of(source))).isEqualTo(staged);
        assertThat(modelCalls.get()).isEqualTo(callsAfterFirstStage);

        store.publish(release, null);
        assertThat(store.retrieve(reader, "Equipment 异常处理")).isNotEmpty();
        assertThat(violations).isEmpty();

        // 拒绝外层 REQUIRED 事务与 SUPPORTS 同步作用域，且在模型调用前失败
        var txManager = new DataSourceTransactionManager(dataSource);
        var requiredTx = new TransactionTemplate(txManager);
        var supportsTx = new TransactionTemplate(txManager);
        supportsTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_SUPPORTS);

        int beforeReject = modelCalls.get();
        var nextRelease = new PgMdsKnowledgeStore.Release(tenant, "v2");
        requiredTx.executeWithoutResult(status -> {
            assertThatThrownBy(() -> store.stageDocx(nextRelease, List.of(source)))
                .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> store.publish(release, "v1")).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> store.retrieve(reader, "Equipment 异常处理"))
                .isInstanceOf(IllegalStateException.class);
        });
        supportsTx.executeWithoutResult(status -> {
            assertThatThrownBy(() -> store.stageDocx(nextRelease, List.of(source)))
                .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> store.publish(release, "v1")).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> store.retrieve(reader, "Equipment 异常处理"))
                .isInstanceOf(IllegalStateException.class);
        });
        assertThat(modelCalls.get()).isEqualTo(beforeReject);
    }

    @Test
    void preservesCustomEmbeddingContentAndValidatesBatchCountDimensionsAndDelegateExceptions() throws Exception {
        DataSource dataSource = testDataSource();
        var observedInputs = new CopyOnWriteArrayList<String>();
        var delegate = new DeterministicEmbeddingModel(64);
        EmbeddingModel customContentModel = new EmbeddingModel() {
            @Override
            public String getEmbeddingContent(Document document) {
                return "custom-prefix:" + document.getText();
            }

            @Override
            public float[] embed(Document document) {
                String content = getEmbeddingContent(document);
                observedInputs.add(content);
                return delegate.embed(content);
            }

            @Override
            public EmbeddingResponse call(EmbeddingRequest request) {
                observedInputs.addAll(request.getInstructions());
                return delegate.call(request);
            }
        };

        var options = new PgMdsKnowledgeStore.Options(PgVectorStore.PgIndexType.NONE, 5, 0.2, 512, 64, 0, false);
        var store = PgMdsKnowledgeStore.open(dataSource, customContentModel, 64, "custom-content-test", options);
        String tenant = UUID.randomUUID().toString();
        var release = new PgMdsKnowledgeStore.Release(tenant, "v1");
        Path sddDoc = DocxBlockParserTest.writeSyntheticSddDocx(tempDir.resolve("custom-content.docx"));
        var source = new PgMdsKnowledgeStore.DocxSource("mes-sdd", sddDoc, null, "Equipment 异常处理");

        store.stageDocx(release, List.of(source));
        assertThat(observedInputs).anyMatch(text -> text.startsWith("custom-prefix:"));

        // 返回向量数量少于输入时在写库前失败
        EmbeddingModel shortBatchModel = new EmbeddingModel() {
            @Override
            public float[] embed(Document document) {
                return new float[64];
            }

            @Override
            public List<float[]> embed(List<Document> documents, EmbeddingOptions opts, BatchingStrategy strategy) {
                return List.of();
            }

            @Override
            public EmbeddingResponse call(EmbeddingRequest request) {
                return new EmbeddingResponse(List.of());
            }
        };
        var shortStore = PgMdsKnowledgeStore.open(dataSource, shortBatchModel, 64, "short-batch", options);
        var badCountRelease = new PgMdsKnowledgeStore.Release(tenant, "v-short");
        assertThatThrownBy(() -> shortStore.stageDocx(badCountRelease, List.of(source)))
            .isInstanceOf(IllegalStateException.class);
        assertThat(countReleaseRows(dataSource, tenant, "v-short")).isZero();

        // 维度不匹配在写库前失败
        var wrongDimStore = PgMdsKnowledgeStore.open(dataSource, new DeterministicEmbeddingModel(32), 64, "wrong-dim",
                options);
        var wrongDimRelease = new PgMdsKnowledgeStore.Release(tenant, "v-wrong-dim");
        assertThatThrownBy(() -> wrongDimStore.stageDocx(wrongDimRelease, List.of(source)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("expected=64")
            .hasMessageContaining("actual=32");
        assertThat(countReleaseRows(dataSource, tenant, "v-wrong-dim")).isZero();

        // delegate 原始异常原样透传且 0 行落库
        class CustomModelFailure extends RuntimeException {

            CustomModelFailure(String message) {
                super(message);
            }

        }
        EmbeddingModel failingModel = new EmbeddingModel() {
            @Override
            public float[] embed(Document document) {
                throw new CustomModelFailure("boom");
            }

            @Override
            public EmbeddingResponse call(EmbeddingRequest request) {
                throw new CustomModelFailure("boom");
            }
        };
        var failingStore = PgMdsKnowledgeStore.open(dataSource, failingModel, 64, "failing-model", options);
        var failedRelease = new PgMdsKnowledgeStore.Release(tenant, "v-fail");
        assertThatThrownBy(() -> failingStore.stageDocx(failedRelease, List.of(source)))
            .isInstanceOf(CustomModelFailure.class)
            .hasMessage("boom");
        assertThat(countReleaseRows(dataSource, tenant, "v-fail")).isZero();
    }

    @Test
    void rollsBackOnProbeFailureAndHandlesConcurrentStagingDeterministically() throws Exception {
        DataSource dataSource = testDataSource();
        var options = new PgMdsKnowledgeStore.Options(PgVectorStore.PgIndexType.NONE, 5, 0.5, 512, 64, 0, false);
        var store = PgMdsKnowledgeStore.open(dataSource, new DeterministicEmbeddingModel(64), 64, "concurrent-test",
                options);
        String tenant = UUID.randomUUID().toString();
        Path sddDoc = DocxBlockParserTest.writeSyntheticSddDocx(tempDir.resolve("rollback.docx"));

        // 探针失败时 release 与 vectors 同时回滚，随后可重试成功
        var brokenRelease = new PgMdsKnowledgeStore.Release(tenant, "v-retry");
        var badProbeSource = new PgMdsKnowledgeStore.DocxSource("mes-sdd", sddDoc, null, "完全不相关的虚构词汇zzzz");
        var goodSource = new PgMdsKnowledgeStore.DocxSource("mes-sdd", sddDoc, null, "Equipment 异常处理");
        assertThatThrownBy(() -> store.stageDocx(brokenRelease, List.of(badProbeSource)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("probe failed");
        assertThat(countReleaseRows(dataSource, tenant, "v-retry")).isZero();
        assertThat(countVectorRows(dataSource, tenant, "v-retry")).isZero();
        assertThatThrownBy(() -> store.publish(brokenRelease, null)).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("not staged");
        int retried = store.stageDocx(brokenRelease, List.of(goodSource));
        assertThat(countVectorRows(dataSource, tenant, "v-retry")).isEqualTo(retried);

        // 并发同版本同指纹：两线程在算向量阶段同步起跑，最终仅落一份向量
        var enteredEmbedding = new CountDownLatch(2);
        var allowProceed = new CountDownLatch(1);
        var delegate = new DeterministicEmbeddingModel(64);
        EmbeddingModel barrierModel = new EmbeddingModel() {
            @Override
            public float[] embed(Document document) {
                return delegate.embed(document);
            }

            @Override
            public List<float[]> embed(List<Document> documents, EmbeddingOptions opts, BatchingStrategy strategy) {
                enteredEmbedding.countDown();
                try {
                    allowProceed.await(5, TimeUnit.SECONDS);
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
        var concurrentStore = PgMdsKnowledgeStore.open(dataSource, barrierModel, 64, "concurrent-test", options);
        var sameRelease = new PgMdsKnowledgeStore.Release(tenant, "v-race-same");
        var pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> f1 = pool.submit(() -> concurrentStore.stageDocx(sameRelease, List.of(goodSource)));
            Future<Integer> f2 = pool.submit(() -> concurrentStore.stageDocx(sameRelease, List.of(goodSource)));
            assertThat(enteredEmbedding.await(5, TimeUnit.SECONDS)).isTrue();
            allowProceed.countDown();
            int c1 = f1.get(10, TimeUnit.SECONDS);
            int c2 = f2.get(10, TimeUnit.SECONDS);
            assertThat(c1).isEqualTo(c2);
            assertThat(countVectorRows(dataSource, tenant, "v-race-same")).isEqualTo(c1);
        }
        finally {
            pool.shutdownNow();
        }

        // 并发同版本异指纹：仅一方成功，另一方抛 immutable，向量数等于胜者切片数
        var diffEntered = new CountDownLatch(2);
        var diffAllow = new CountDownLatch(1);
        var secondCalled = new AtomicBoolean();
        EmbeddingModel diffBarrierModel = new EmbeddingModel() {
            @Override
            public float[] embed(Document document) {
                return delegate.embed(document);
            }

            @Override
            public List<float[]> embed(List<Document> documents, EmbeddingOptions opts, BatchingStrategy strategy) {
                if (diffEntered.getCount() > 0) {
                    diffEntered.countDown();
                }
                try {
                    diffAllow.await(5, TimeUnit.SECONDS);
                }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                secondCalled.set(true);
                return delegate.embed(documents, opts, strategy);
            }

            @Override
            public EmbeddingResponse call(EmbeddingRequest request) {
                return delegate.call(request);
            }
        };
        var diffStore = PgMdsKnowledgeStore.open(dataSource, diffBarrierModel, 64, "concurrent-test", options);
        var diffRelease = new PgMdsKnowledgeStore.Release(tenant, "v-race-diff");
        var altSource = new PgMdsKnowledgeStore.DocxSource("mes-sdd-alt", sddDoc, "alice", "Capability 异常处理");
        var pool2 = Executors.newFixedThreadPool(2);
        try {
            Future<String> r1 = pool2.submit(() -> {
                try {
                    return "OK:" + diffStore.stageDocx(diffRelease, List.of(goodSource));
                }
                catch (IllegalStateException ex) {
                    return "ERR:" + ex.getMessage();
                }
            });
            Future<String> r2 = pool2.submit(() -> {
                try {
                    return "OK:" + diffStore.stageDocx(diffRelease, List.of(altSource));
                }
                catch (IllegalStateException ex) {
                    return "ERR:" + ex.getMessage();
                }
            });
            assertThat(diffEntered.await(5, TimeUnit.SECONDS)).isTrue();
            diffAllow.countDown();
            List<String> outcomes = List.of(r1.get(10, TimeUnit.SECONDS), r2.get(10, TimeUnit.SECONDS));
            assertThat(outcomes.stream().filter(s -> s.startsWith("OK:")).count()).isEqualTo(1);
            assertThat(outcomes.stream().filter(s -> s.startsWith("ERR:") && s.contains("immutable")).count())
                .isEqualTo(1);
            int winnerCount = Integer
                .parseInt(outcomes.stream().filter(s -> s.startsWith("OK:")).findFirst().orElseThrow().substring(3));
            assertThat(countVectorRows(dataSource, tenant, "v-race-diff")).isEqualTo(winnerCount);
        }
        finally {
            pool2.shutdownNow();
        }
    }

    private static PgMdsKnowledgeStore openStore(EmbeddingModel model, PgMdsKnowledgeStore.Options options) {
        return PgMdsKnowledgeStore.open(testDataSource(), model, 64, "deterministic-test", options);
    }

    private static DataSource testDataSource() {
        String url = System.getenv()
            .getOrDefault("MDS_KNOWLEDGE_PG_URL", "jdbc:postgresql://127.0.0.1:55432/context_rag_test");
        String user = System.getenv().getOrDefault("MDS_KNOWLEDGE_PG_USER", "context_rag");
        String pass = System.getenv().getOrDefault("MDS_KNOWLEDGE_PG_PASSWORD", "context_rag_local");
        return new DriverManagerDataSource(url, user, pass);
    }

    private static int countReleaseRows(DataSource dataSource, String tenant, String version) {
        Integer count = new JdbcTemplate(dataSource).queryForObject(
                "SELECT count(*) FROM mds_knowledge_release WHERE tenant = ? AND version = ?", Integer.class, tenant,
                version);
        return count == null ? 0 : count;
    }

    private static int countVectorRows(DataSource dataSource, String tenant, String version) {
        String tenantKey = java.util.Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(tenant.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String versionKey = java.util.Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(version.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Integer count = new JdbcTemplate(dataSource).queryForObject(
                "SELECT count(*) FROM mds_knowledge_vectors WHERE metadata->>'tenant_key' = ? AND metadata->>'version_key' = ?",
                Integer.class, tenantKey, versionKey);
        return count == null ? 0 : count;
    }

    static final class DeterministicEmbeddingModel implements EmbeddingModel {

        private final int dimensions;

        DeterministicEmbeddingModel(int dimensions) {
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
            String lower = text.toLowerCase(java.util.Locale.ROOT);
            for (int i = 0; i < lower.length(); i++) {
                char c = lower.charAt(i);
                if (!Character.isWhitespace(c)) {
                    int bucket = Math.floorMod(c, dimensions);
                    vec[bucket] += 1.0f;
                    if (i + 1 < lower.length()) {
                        int bigram = Math.floorMod(c * 31 + lower.charAt(i + 1), dimensions);
                        vec[bigram] += 1.5f;
                    }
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
