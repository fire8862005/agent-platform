package quick.start.boot.mdsassistant;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "MDS_STORAGE_PG_TEST", matches = "true")
class MdsPostgresStorageTest {

    @TempDir
    Path temporary;

    @Test
    void conversationSurvivesReopenAndOwnerIsolationRemainsEffective() {
        var configuration = new MdsQueryAuditConfiguration();
        var owner = new JdbcMdsConversationStore.Owner("issuer", "alice");
        String id = UUID.randomUUID().toString();
        try (var source = configuration.mdsConversationDataSource(url(), user(), password(), schema())) {
            var store = new JdbcMdsConversationStore(source, Duration.ofDays(1), Clock.systemUTC());
            var snapshot = store.open(owner, id);
            store.append(owner, id, snapshot.generation(), snapshot.revision(), "中文问题", "回答");
        }
        try (var source = configuration.mdsConversationDataSource(url(), user(), password(), schema())) {
            var reopened = new JdbcMdsConversationStore(source, Duration.ofDays(1), Clock.systemUTC());
            assertThat(reopened.history(owner, id)).extracting(JdbcMdsConversationStore.Turn::answer)
                .containsExactly("回答");
            assertThat(reopened.history(new JdbcMdsConversationStore.Owner("issuer", "bob"), id)).isEmpty();
        }
    }

    @Test
    void auditInitializesIdempotentlyInItsOwnSchema() {
        var configuration = new MdsQueryAuditConfiguration();
        String id = UUID.randomUUID().toString();
        try (var source = configuration.mdsAuditDataSource(url(), user(), password(), schema() + "_audit")) {
            var store = configuration.mdsQueryAuditStore(source);
            configuration.mdsQueryAuditStore(source);
            store.append(new MdsQueryAudit(id, "actor", Instant.now(), "KNOWLEDGE_QA", null,
                    MdsQueryAudit.Outcome.SUCCEEDED, "knowledge", 1, 1, null));
            assertThat(new JdbcTemplate(source).queryForObject(
                    "SELECT COUNT(*) FROM MDS_ASSISTANT_QUERY_AUDIT WHERE request_id = ?", Integer.class, id))
                .isEqualTo(1);
        }
    }

    @Test
    void metadataChecksRespectPostgresCaseFoldingAndCurrentSchema() {
        var configuration = new MdsQueryAuditConfiguration();
        try (var source = configuration.mdsAuditDataSource(url(), user(), password(), schema())) {
            var jdbc = new JdbcTemplate(source);
            jdbc.execute("CREATE TABLE " + schema() + "_other.example (id INTEGER, generation TEXT)");
            jdbc.execute("CREATE INDEX idx_example ON " + schema() + "_other.example (id)");
            jdbc.execute("CREATE TABLE example (id INTEGER)");
            JdbcSchemaSupport.ensureColumn(jdbc, "EXAMPLE", "generation", "TEXT");
            JdbcSchemaSupport.ensureIndex(jdbc, "EXAMPLE", "IDX_EXAMPLE", "id");
            JdbcSchemaSupport.ensureColumn(jdbc, "EXAMPLE", "generation", "TEXT");
            JdbcSchemaSupport.ensureIndex(jdbc, "EXAMPLE", "IDX_EXAMPLE", "id");
            jdbc.update("INSERT INTO example VALUES (1, 'current')");
            assertThat(jdbc.queryForObject("SELECT generation FROM example", String.class)).isEqualTo("current");
            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM pg_indexes WHERE schemaname = ? AND indexname = 'idx_example'", Integer.class,
                    schema()))
                .isEqualTo(1);
        }
    }

    @Test
    void knowledgeUsesExplicitSchemaAndReopensWithoutTheDocument() throws Exception {
        var source = new DriverManagerDataSource(url(), user(), password());
        var model = new PgMdsKnowledgeStoreTest.DeterministicEmbeddingModel(64);
        var options = PgMdsKnowledgeStore.Options.defaults();
        String knowledgeSchema = schema() + "_knowledge";
        var writer = PgMdsKnowledgeStore.open(source, model, 64, "test", options, knowledgeSchema);
        String tenant = UUID.randomUUID().toString();
        var release = new PgMdsKnowledgeStore.Release(tenant, "v1");
        Path document = DocxBlockParserTest.writeSyntheticSddDocx(temporary.resolve("source.docx"));
        writer.stageDocx(release, List.of(new PgMdsKnowledgeStore.DocxSource("sdd", document, null, "Equipment 异常处理")));
        writer.publish(release, null);
        java.nio.file.Files.delete(document);
        var reopened = PgMdsKnowledgeStore.open(source, model, 64, "test", options, knowledgeSchema);
        assertThat(reopened.retrieve(new MdsKnowledgeRetriever.Reader(tenant, "alice"), "Equipment 异常处理")).isNotEmpty();
        assertThat(new JdbcTemplate(source)
            .queryForObject("SELECT COUNT(*) FROM " + knowledgeSchema + ".mds_knowledge_active", Integer.class))
            .isEqualTo(1);
    }

    private static String url() {
        return System.getenv("AGENT_PG_TEST_URL");
    }

    private static String user() {
        return System.getenv("AGENT_PG_TEST_USER");
    }

    private static String password() {
        return System.getenv("AGENT_PG_TEST_PASSWORD");
    }

    private static String schema() {
        String schema = System.getenv("AGENT_PG_TEST_SCHEMA");
        if (schema == null || !schema.matches("agent_test_[a-f0-9]{8}"))
            throw new IllegalArgumentException("Dedicated test schema required");
        return schema;
    }

}
