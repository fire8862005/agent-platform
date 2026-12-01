package quick.start.boot.agentplatform.knowledge.pgvector;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import quick.start.boot.agentplatform.knowledge.pgvector.KnowledgeReleaseRepository.KnowledgeChunk;
import quick.start.boot.agentplatform.knowledge.pgvector.KnowledgeReleaseRepository.KnowledgeSource;
import quick.start.boot.agentplatform.knowledge.pgvector.KnowledgeReleaseRepository.Reader;
import quick.start.boot.agentplatform.knowledge.pgvector.KnowledgeReleaseRepository.Release;
import quick.start.boot.agentplatform.knowledge.pgvector.PgVectorKnowledgeRepository.Options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KnowledgeReleaseRepositoryContractTest {

    @Test
    void constructorDoesNotExecuteAnyDatabaseConnectionOrSql() {
        DataSource noTouchDataSource = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(),
                new Class<?>[] { DataSource.class }, (proxy, method, args) -> {
                    throw new AssertionError("constructor must not touch DataSource: " + method.getName());
                });
        var repo = new PgVectorKnowledgeRepository(noTouchDataSource, unusedModel(), 64, "model:64",
                Options.defaults());
        assertThat(repo).isNotNull();
    }

    @Test
    void validatesDomainValueObjectsReservedMetadataAndSnapshotsImmutably() {
        assertThatThrownBy(() -> new Release(" ", "v1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Release("t1", "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Reader("t1", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Reader("t1", " ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new KnowledgeChunk(" ", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new KnowledgeChunk("text", " ")).isInstanceOf(IllegalArgumentException.class);

        for (String reserved : KnowledgeReleaseRepository.RESERVED_METADATA_KEYS) {
            assertThatThrownBy(() -> new KnowledgeChunk("text", null, Map.of(reserved, "x")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reserved");
        }

        assertThatThrownBy(() -> new KnowledgeChunk("text", null, Map.of("bad", Double.NaN)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new KnowledgeChunk("text", null, Map.of("bad", Double.POSITIVE_INFINITY)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new KnowledgeChunk("text", null, Map.of("nested", List.of("a"))))
            .isInstanceOf(IllegalArgumentException.class);

        var mutableMeta = new LinkedHashMap<String, Object>();
        mutableMeta.put("tag", "sdd");
        mutableMeta.put("weight", -0.0d);
        var chunk = new KnowledgeChunk("body", "H1", mutableMeta);
        mutableMeta.put("tag", "mutated");
        assertThat(chunk.metadata().get("tag")).isEqualTo("sdd");
        assertThat(Double.doubleToLongBits((Double) chunk.metadata().get("weight")))
            .isEqualTo(Double.doubleToLongBits(0.0d));

        var mutableChunks = new ArrayList<KnowledgeChunk>();
        mutableChunks.add(chunk);
        var source = new KnowledgeSource("doc-1", null, "probe", mutableChunks);
        mutableChunks.clear();
        assertThat(source.chunks()).hasSize(1);
    }

    @Test
    void schemaRendererEnforcesStrictIdentifiersAndSupportedIndexTypes() {
        String hnswSql = PgVectorKnowledgeSchema.renderSql("public", "mds_knowledge", 1024,
                PgVectorStore.PgIndexType.HNSW);
        assertThat(hnswSql).contains("\"public\".\"mds_knowledge_vectors\"")
            .contains("vector(1024)")
            .contains("CREATE INDEX IF NOT EXISTS \"mds_knowledge_vectors_index\"")
            .contains("USING hnsw (embedding vector_cosine_ops)")
            .contains("\"public\".\"mds_knowledge_release\"")
            .contains("\"public\".\"mds_knowledge_active\"");

        String noneSql = PgVectorKnowledgeSchema.renderSql("public", "sample_knowledge", 64,
                PgVectorStore.PgIndexType.NONE);
        assertThat(noneSql).contains("\"public\".\"sample_knowledge_vectors\"")
            .doesNotContain("USING hnsw")
            .doesNotContain("CREATE INDEX");

        assertThatThrownBy(() -> PgVectorKnowledgeSchema.renderSql("Public", "ok", 64, PgVectorStore.PgIndexType.NONE))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                () -> PgVectorKnowledgeSchema.renderSql("public", "bad;drop", 64, PgVectorStore.PgIndexType.NONE))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                () -> PgVectorKnowledgeSchema.renderSql("public", "a".repeat(41), 64, PgVectorStore.PgIndexType.NONE))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                () -> PgVectorKnowledgeSchema.renderSql("public", "ok", 64, PgVectorStore.PgIndexType.IVFFLAT))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fingerprintIsInvariantToSourceAndMetadataOrderAndSensitiveToEverySemanticField() {
        DataSource noTouch = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(),
                new Class<?>[] { DataSource.class }, (proxy, method, args) -> {
                    throw new AssertionError("unexpected DB call");
                });
        var repoA = new PgVectorKnowledgeRepository(noTouch, unusedModel(), 64, "model-a:64", Options.defaults());
        var repoB = new PgVectorKnowledgeRepository(noTouch, unusedModel(), 64, "model-b:64", Options.defaults());

        var meta1 = new LinkedHashMap<String, Object>();
        meta1.put("k1", "v1");
        meta1.put("k2", -0.0d);
        var meta2 = new LinkedHashMap<String, Object>();
        meta2.put("k2", 0.0d);
        meta2.put("k1", "v1");

        var s1 = new KnowledgeSource("a", null, "p1",
                List.of(new KnowledgeChunk("c1", "H1", meta1), new KnowledgeChunk("c2", null, Map.of("n", 1))));
        var s2 = new KnowledgeSource("b", "alice", "p2", List.of(new KnowledgeChunk("c3", "H2", Map.of())));

        var s1ReorderedMeta = new KnowledgeSource("a", null, "p1",
                List.of(new KnowledgeChunk("c1", "H1", meta2), new KnowledgeChunk("c2", null, Map.of("n", 1))));

        // source 排列顺序与 metadata 插入顺序变化，指纹保持一致
        String base = repoA.fingerprint(List.of(s1, s2));
        assertThat(repoA.fingerprint(List.of(s1ReorderedMeta, s2))).isEqualTo(base);

        // embeddingProfile 变化
        assertThat(repoB.fingerprint(List.of(s1, s2))).isNotEqualTo(base);
        // chunk 顺序变化
        var s1SwappedChunks = new KnowledgeSource("a", null, "p1",
                List.of(new KnowledgeChunk("c2", null, Map.of("n", 1)), new KnowledgeChunk("c1", "H1", meta1)));
        assertThat(repoA.fingerprint(List.of(s1SwappedChunks, s2))).isNotEqualTo(base);
        // headingPath 变化
        var s1DiffHeading = new KnowledgeSource("a", null, "p1",
                List.of(new KnowledgeChunk("c1", "H1-changed", meta1), new KnowledgeChunk("c2", null, Map.of("n", 1))));
        assertThat(repoA.fingerprint(List.of(s1DiffHeading, s2))).isNotEqualTo(base);
        // 可见性 subject 变化
        var s1Private = new KnowledgeSource("a", "bob", "p1",
                List.of(new KnowledgeChunk("c1", "H1", meta1), new KnowledgeChunk("c2", null, Map.of("n", 1))));
        assertThat(repoA.fingerprint(List.of(s1Private, s2))).isNotEqualTo(base);
        // probe 变化
        var s1DiffProbe = new KnowledgeSource("a", null, "p1-diff",
                List.of(new KnowledgeChunk("c1", "H1", meta1), new KnowledgeChunk("c2", null, Map.of("n", 1))));
        assertThat(repoA.fingerprint(List.of(s1DiffProbe, s2))).isNotEqualTo(base);
        // metadata 类型变化（int 1 vs long 1L）
        var s1LongMeta = new KnowledgeSource("a", null, "p1",
                List.of(new KnowledgeChunk("c1", "H1", meta1), new KnowledgeChunk("c2", null, Map.of("n", 1L))));
        assertThat(repoA.fingerprint(List.of(s1LongMeta, s2))).isNotEqualTo(base);
    }

    @Test
    void optionsRejectsInvalidBoundsAndUnsupportedIndexTypes() {
        assertThatThrownBy(() -> new Options("public", "ok", PgVectorStore.PgIndexType.IVFFLAT, 5, 0.35, 16, 1000, 0,
                false, 30, 5000))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Options("public", "ok", PgVectorStore.PgIndexType.NONE, 0, 0.35, 16, 1000, 0,
                false, 30, 5000))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Options("public", "ok", PgVectorStore.PgIndexType.NONE, 5, Double.NaN, 16, 1000, 0,
                false, 30, 5000))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                () -> new Options("public", "ok", PgVectorStore.PgIndexType.NONE, 5, 1.1, 16, 1000, 0, false, 30, 5000))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                () -> new Options("public", "ok", PgVectorStore.PgIndexType.NONE, 5, 0.35, 0, 1000, 0, false, 30, 5000))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                () -> new Options("public", "ok", PgVectorStore.PgIndexType.NONE, 5, 0.35, 16, 0, 0, false, 30, 5000))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Options("public", "ok", PgVectorStore.PgIndexType.NONE, 5, 0.35, 16, 1000, -1,
                false, 30, 5000))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                () -> new Options("public", "ok", PgVectorStore.PgIndexType.NONE, 5, 0.35, 16, 1000, 0, false, 0, 5000))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                () -> new Options("public", "ok", PgVectorStore.PgIndexType.NONE, 5, 0.35, 16, 1000, 0, false, 30, 0))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 1000 })
    void acceptsHnswEfSearchBoundaryValues(int efSearch) {
        var options = new Options("public", "ok", PgVectorStore.PgIndexType.HNSW, 5, 0.35, 16, 1000, efSearch, false,
                30, 5000);
        assertThat(options.hnswEfSearch()).isEqualTo(efSearch);
    }

    @ParameterizedTest
    @ValueSource(ints = { -1, 1001 })
    void rejectsOutOfRangeHnswEfSearchBeforeRepositoryCreation(int efSearch) {
        assertThatThrownBy(() -> new Options("public", "ok", PgVectorStore.PgIndexType.HNSW, 5, 0.35, 16, 1000,
                efSearch, false, 30, 5000))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("hnswEfSearch");
    }

    private static EmbeddingModel unusedModel() {
        return new EmbeddingModel() {
            @Override
            public float[] embed(Document document) {
                throw new AssertionError("should not be called");
            }

            @Override
            public EmbeddingResponse call(EmbeddingRequest request) {
                throw new AssertionError("should not be called");
            }
        };
    }

}
