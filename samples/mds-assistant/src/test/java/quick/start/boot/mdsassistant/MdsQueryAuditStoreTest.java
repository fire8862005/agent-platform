package quick.start.boot.mdsassistant;

import java.time.Instant;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import static org.assertj.core.api.Assertions.assertThat;

class MdsQueryAuditStoreTest {

    @Test
    void persistsOnlyStructuredMetadataForAQuery() {
        var dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:mds-audit;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new org.springframework.core.io.ClassPathResource("db/mds-query-audit.sql"))
            .execute(dataSource);
        var store = new JdbcMdsQueryAuditStore(new JdbcTemplate(dataSource));
        var event = new MdsQueryAudit(UUID.randomUUID().toString(), "mds-user", Instant.parse("2026-01-01T00:00:00Z"),
                "BUSINESS_QUERY", "cpo.operation.overview", MdsQueryAudit.Outcome.SUCCEEDED,
                "/utility/cpo-flow/searchDetail + /utility/flow/step/searchStepList", 4, 1820, null);

        store.append(event);

        var row = new JdbcTemplate(dataSource).queryForMap(
                "SELECT request_id, actor, intent, capability, outcome, source, result_count, duration_ms, error_code "
                        + "FROM MDS_ASSISTANT_QUERY_AUDIT WHERE request_id = ?",
                event.requestId());
        assertThat(row).containsEntry("request_id", event.requestId())
            .containsEntry("actor", "mds-user")
            .containsEntry("intent", "BUSINESS_QUERY")
            .containsEntry("capability", "cpo.operation.overview")
            .containsEntry("outcome", "SUCCEEDED")
            .containsEntry("result_count", 4)
            .containsEntry("duration_ms", 1820L);
        assertThat(row.get("error_code")).isNull();
        assertThat(row).doesNotContainKeys("message", "answer", "access_token", "result_json");
    }

}
