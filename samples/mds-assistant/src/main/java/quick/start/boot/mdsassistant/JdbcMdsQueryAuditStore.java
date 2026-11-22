package quick.start.boot.mdsassistant;

import java.sql.Timestamp;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;

final class JdbcMdsQueryAuditStore implements MdsQueryAuditStore {

    private static final String INSERT = """
            INSERT INTO MDS_ASSISTANT_QUERY_AUDIT
              (request_id, actor, occurred_at, intent, capability, outcome, source, result_count, duration_ms, error_code)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private final JdbcTemplate jdbc;

    JdbcMdsQueryAuditStore(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Override
    public void append(MdsQueryAudit event) {
        Objects.requireNonNull(event, "event");
        jdbc.update(INSERT, event.requestId(), event.actor(), Timestamp.from(event.occurredAt()), event.intent(),
                event.capability(), event.outcome().name(), event.source(), event.resultCount(), event.durationMs(),
                event.errorCode());
    }

}
