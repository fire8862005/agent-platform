package quick.start.boot.agentplatform.sample.context;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "CONTEXT_RAG_PG_TEST", matches = "true")
class PgKnowledgeLibraryTest {

    @TempDir
    Path directory;

    @Test
    void onlyPublishesVerifiedSnapshotsAndFiltersByTenantVersionAndSubject() throws Exception {
        String tenant = UUID.randomUUID().toString();
        var reader = new PgKnowledgeLibrary.Reader(tenant, "alice");
        var first = new PgKnowledgeLibrary.Release(tenant, "v1");
        var second = new PgKnowledgeLibrary.Release(tenant, "v2");
        var library = open();
        var old = source("old", null, "memory old public", "memory");
        var newer = source("new", null, "memory new public", "memory");
        var privateFaq = source("private", "alice", "rag alice only", "rag");

        var oldPrivateFaq = source("old-private", "alice", "rag alice obsolete", "rag");
        library.stage(first, List.of(old, oldPrivateFaq));
        library.stage(first, List.of(oldPrivateFaq, old));
        assertThat(library.retrieve(reader, "memory")).isEmpty();
        assertThatThrownBy(() -> library.stage(first, List.of(newer))).hasMessageContaining("immutable");
        library.publish(first, null);

        var bad = source("broken", null, "memory faulty", "unknown");
        assertThatThrownBy(() -> library.stage(second, List.of(bad))).hasMessageContaining("probe failed");
        assertThatThrownBy(() -> library.publish(second, "v1")).hasMessageContaining("not staged");
        library.stage(second, List.of(newer, privateFaq));
        var reopened = open();
        assertThat(reopened.retrieve(reader, "memory")).extracting(d -> d.getText())
            .containsExactly("memory old public");
        assertThatThrownBy(() -> reopened.publish(second, "stale"))
            .isInstanceOf(java.util.ConcurrentModificationException.class);
        reopened.publish(second, "v1");
        reopened.publish(second, "v1");
        assertThat(reopened.retrieve(reader, "memory")).extracting(d -> d.getText())
            .containsExactly("memory new public");
        assertThat(reopened.retrieve(reader, "rag")).extracting(d -> d.getText()).containsExactly("rag alice only");
        assertThat(reopened.retrieve(new PgKnowledgeLibrary.Reader(tenant, "bob"), "rag")).isEmpty();
        String other = UUID.randomUUID().toString();
        var otherRelease = new PgKnowledgeLibrary.Release(other, "v2");
        reopened.stage(otherRelease, List.of(source("other", null, "memory other tenant", "memory"),
                source("other-private", "alice", "rag other tenant", "rag")));
        reopened.publish(otherRelease, null);
        assertThat(reopened.retrieve(new PgKnowledgeLibrary.Reader(other, "alice"), "memory"))
            .extracting(d -> d.getText())
            .containsExactly("memory other tenant");
        assertThat(reopened.retrieve(reader, "rag")).extracting(d -> d.getText()).containsExactly("rag alice only");
        assertThat(reopened.retrieve(new PgKnowledgeLibrary.Reader(tenant, "alice' || true"), "rag")).isEmpty();

        // 验证引用投影契约（chunkId, sourceId, version）完整保持兼容
        var citations = RagAnswerService.citations(reopened.retrieve(reader, "rag"));
        assertThat(citations).hasSize(1);
        assertThat(citations.getFirst().sourceId()).isEqualTo("private");
        assertThat(citations.getFirst().version()).isEqualTo("v2");
        assertThat(citations.getFirst().chunkId()).isNotBlank();

        // 验证旧版指纹行：已发布旧版本仍可读，但按新指纹重入旧版本号会被不可变约束明确拒绝
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(
                new DriverManagerDataSource(System.getenv("AGENT_PG_TEST_URL"), System.getenv("AGENT_PG_TEST_USER"),
                        System.getenv("AGENT_PG_TEST_PASSWORD")));
        jdbc.update(
                "UPDATE " + System.getenv("AGENT_PG_TEST_SCHEMA")
                        + "_context.sample_knowledge_release SET fingerprint = ? WHERE tenant = ? AND version = ?",
                "legacy-v1-json-sha256-digest", tenant, "v2");
        assertThat(reopened.retrieve(reader, "memory")).extracting(d -> d.getText())
            .containsExactly("memory new public");
        assertThatThrownBy(() -> reopened.stage(second, List.of(newer, privateFaq)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("immutable");
    }

    private PgKnowledgeLibrary.Source source(String id, String subject, String text, String probe) throws Exception {
        return new PgKnowledgeLibrary.Source(id, Files.writeString(directory.resolve(id), text),
                KnowledgeFiles.Kind.POLICY, subject, probe);
    }

    private static PgKnowledgeLibrary open() {
        var dataSource = new DriverManagerDataSource(System.getenv("AGENT_PG_TEST_URL"),
                System.getenv("AGENT_PG_TEST_USER"), System.getenv("AGENT_PG_TEST_PASSWORD"));
        var lexical = new KnowledgeIndexTest.LexicalEmbeddings();
        org.springframework.ai.embedding.EmbeddingModel embeddings = new org.springframework.ai.embedding.EmbeddingModel() {
            public float[] embed(org.springframework.ai.document.Document document) {
                return java.util.Arrays.copyOf(lexical.embed(document), 1024);
            }

            public org.springframework.ai.embedding.EmbeddingResponse call(
                    org.springframework.ai.embedding.EmbeddingRequest request) {
                return new org.springframework.ai.embedding.EmbeddingResponse(lexical.call(request)
                    .getResults()
                    .stream()
                    .map(result -> new org.springframework.ai.embedding.Embedding(
                            java.util.Arrays.copyOf(result.getOutput(), 1024), result.getIndex()))
                    .toList());
            }
        };
        return PgKnowledgeLibrary.open(dataSource, embeddings, 1024, "lexical-test",
                System.getenv("AGENT_PG_TEST_SCHEMA") + "_context");
    }

}
