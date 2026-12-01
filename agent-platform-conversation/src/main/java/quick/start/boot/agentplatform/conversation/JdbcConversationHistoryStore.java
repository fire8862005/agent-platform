package quick.start.boot.agentplatform.conversation;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import quick.start.boot.agentplatform.core.StructuredDigests;

/** JDBC 实现使用短事务读取一致的快照并提交轮次，DDL 由应用管理。 */
public final class JdbcConversationHistoryStore implements ConversationHistoryStore {

    private static final String SELECT_TURNS = """
            SELECT turn_id, revision, question, answer, occurred_at FROM AGENT_CONVERSATION_TURN
            WHERE conversation_key = ? AND generation = ?
            """;

    private static final RowMapper<Turn> TURN = (row, index) -> new Turn(UUID.fromString(row.getString("turn_id")),
            row.getLong("revision"), row.getString("question"), row.getString("answer"),
            Instant.parse(row.getString("occurred_at")));

    private final JdbcTemplate jdbc;

    private final TransactionTemplate transactions;

    private final Clock clock;

    public JdbcConversationHistoryStore(DataSource source) {
        this(source, Clock.systemUTC());
    }

    public JdbcConversationHistoryStore(DataSource source, Clock clock) {
        Objects.requireNonNull(source, "source");
        this.jdbc = new JdbcTemplate(source);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Version create(Key key) {
        var generation = UUID.randomUUID();
        jdbc.update("INSERT INTO AGENT_CONVERSATION (conversation_key, generation, revision) VALUES (?, ?, 0)",
                storageId(key), generation.toString());
        return new Version(generation, 0);
    }

    @Override
    public Snapshot recent(Key key, int limit) {
        requirePositiveLimit(limit);
        var id = storageId(key);
        return Objects.requireNonNull(transactions.execute(status -> {
            var version = jdbc.query("""
                    SELECT generation, revision FROM AGENT_CONVERSATION WHERE conversation_key = ? FOR UPDATE
                    """, (row, index) -> new Version(UUID.fromString(row.getString(1)), row.getLong(2)), id)
                .stream()
                .findFirst()
                .orElseThrow(NotFound::new);
            return new Snapshot(version, turns(id, version.generation(), version.revision(), limit).reversed());
        }));
    }

    @Override
    public List<Turn> history(Key key, Version observed, Optional<Long> before, int limit) {
        requirePositiveLimit(limit);
        long through = observed.revision();
        if (before.isPresent()) {
            long cursor = before.get();
            if (cursor < 1) {
                throw new IllegalArgumentException("before must be a positive revision");
            }
            through = Math.min(through, cursor - 1);
        }
        return List.copyOf(turns(storageId(key), observed.generation(), through, limit));
    }

    @Override
    public Optional<Turn> find(Key key, UUID generation, UUID turnId) {
        return jdbc
            .query(SELECT_TURNS + " AND turn_id = ?", TURN, storageId(key), generation.toString(), turnId.toString())
            .stream()
            .findFirst();
    }

    @Override
    public Turn append(Key key, Version expected, UUID turnId, String question, String answer) {
        var id = storageId(key);
        String generation = expected.generation().toString();
        long revision = Math.incrementExact(expected.revision());
        var turn = new Turn(turnId, revision, question, answer, clock.instant());
        try {
            transactions.executeWithoutResult(status -> {
                int changed = jdbc.update("""
                        UPDATE AGENT_CONVERSATION SET revision = ?
                        WHERE conversation_key = ? AND generation = ? AND revision = ?
                        """, revision, id, generation, expected.revision());
                if (changed != 1) {
                    throw new Conflict();
                }
                jdbc.update("""
                        INSERT INTO AGENT_CONVERSATION_TURN
                            (conversation_key, generation, revision, turn_id, question, answer, occurred_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """, id, generation, revision, turn.id().toString(), turn.question(), turn.answer(),
                        turn.occurredAt().toString());
            });
        }
        catch (DuplicateKeyException duplicate) {
            throw new Conflict();
        }
        return turn;
    }

    @Override
    public boolean delete(Key key, UUID generation) {
        return jdbc.update("DELETE FROM AGENT_CONVERSATION WHERE conversation_key = ? AND generation = ?",
                storageId(key), generation.toString()) == 1;
    }

    private List<Turn> turns(String id, UUID generation, long through, int limit) {
        return jdbc.query(SELECT_TURNS + " AND revision <= ? ORDER BY revision DESC LIMIT ?", TURN, id,
                generation.toString(), through, limit);
    }

    private static void requirePositiveLimit(int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be positive");
        }
    }

    private static String storageId(Key key) {
        return StructuredDigests.sha256Hex(key.namespace(), key.tenant(), key.subject(), key.conversationId());
    }

}
