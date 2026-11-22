package quick.start.boot.mdsassistant;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ConcurrentModificationException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * MDS transcript storage. Identity and retention policy are supplied by the application.
 */
final class JdbcMdsConversationStore {

    private static final int PLANNER_HISTORY_TURNS = 10;

    private static final String SELECT_TURNS = """
            SELECT question, answer, occurred_at FROM MDS_ASSISTANT_CONVERSATION_TURN
            WHERE owner_id = ? AND conversation_id = ?
            """;

    private static final RowMapper<Turn> TURN_MAPPER = (rs, row) -> new Turn(rs.getString(1), rs.getString(2),
            rs.getTimestamp(3).toInstant());

    private final JdbcTemplate jdbc;

    private final TransactionTemplate transactions;

    private final Duration retention;

    private final Clock clock;

    JdbcMdsConversationStore(DataSource dataSource, Duration retention, Clock clock) {
        if (retention.isZero() || retention.isNegative()) {
            throw new IllegalArgumentException("conversation retention must be positive");
        }
        var source = Objects.requireNonNull(dataSource, "dataSource");
        this.jdbc = new JdbcTemplate(source);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        this.retention = retention;
        this.clock = Objects.requireNonNull(clock, "clock");
        new ResourceDatabasePopulator(new ClassPathResource("db/mds-conversation.sql")).execute(source);
        JdbcSchemaSupport.ensureColumn(jdbc, "MDS_ASSISTANT_CONVERSATION", "generation",
                "VARCHAR(36) NOT NULL DEFAULT 'legacy'");
        JdbcSchemaSupport.ensureIndex(jdbc, "MDS_ASSISTANT_CONVERSATION", "IDX_MDS_ASSISTANT_CONVERSATION_OWNER_TIME",
                "owner_id, updated_at");
        purgeExpired();
    }

    Snapshot open(Owner owner, String conversationId) {
        validateId(conversationId);
        purgeExpired();
        String ownerId = owner.storageId();
        Instant now = clock.instant();
        try {
            jdbc.update("""
                    INSERT INTO MDS_ASSISTANT_CONVERSATION
                        (owner_id, conversation_id, generation, revision, created_at, updated_at, expires_at)
                    VALUES (?, ?, ?, 0, ?, ?, ?)
                    """, ownerId, conversationId, java.util.UUID.randomUUID().toString(), now, now,
                    now.plus(retention));
        }
        catch (DuplicateKeyException existing) {
            // A concurrent request already created this owner's conversation.
        }
        return transactions.execute(status -> {
            var rows = jdbc.query("""
                    SELECT generation, revision, expires_at FROM MDS_ASSISTANT_CONVERSATION
                    WHERE owner_id = ? AND conversation_id = ? FOR UPDATE
                    """,
                    (rs, row) -> new ConversationState(rs.getString(1), rs.getLong(2), rs.getTimestamp(3).toInstant()),
                    ownerId, conversationId);
            if (rows.isEmpty() || !rows.getFirst().expiresAt().isAfter(now)) {
                throw new IllegalStateException("conversation is unavailable");
            }
            return new Snapshot(rows.getFirst().generation(), rows.getFirst().revision(), jdbc
                .query(SELECT_TURNS + "ORDER BY turn_number DESC LIMIT ?", TURN_MAPPER, ownerId, conversationId,
                        PLANNER_HISTORY_TURNS)
                .reversed());
        });
    }

    String create(Owner owner) {
        String conversationId = java.util.UUID.randomUUID().toString();
        open(owner, conversationId);
        return conversationId;
    }

    Snapshot find(Owner owner, String conversationId) {
        validateId(conversationId);
        purgeExpired();
        String ownerId = owner.storageId();
        return transactions.execute(status -> {
            var rows = jdbc.query("""
                    SELECT generation, revision FROM MDS_ASSISTANT_CONVERSATION
                    WHERE owner_id = ? AND conversation_id = ? AND expires_at > ? FOR UPDATE
                    """, (rs, row) -> new Snapshot(rs.getString(1), rs.getLong(2), List.of()), ownerId, conversationId,
                    clock.instant());
            return rows.isEmpty() ? Snapshot.empty()
                    : new Snapshot(rows.getFirst().generation(), rows.getFirst().revision(),
                            jdbc.query(SELECT_TURNS + "ORDER BY turn_number", TURN_MAPPER, ownerId, conversationId));
        });
    }

    List<Turn> history(Owner owner, String conversationId) {
        return find(owner, conversationId).turns();
    }

    List<Conversation> list(Owner owner) {
        purgeExpired();
        return jdbc.query(
                """
                        SELECT conversation_id, title, created_at, updated_at
                        FROM MDS_ASSISTANT_CONVERSATION
                        WHERE owner_id = ? AND expires_at > ?
                        ORDER BY updated_at DESC
                        """, (rs, row) -> new Conversation(rs.getString(1), rs.getString(2),
                        rs.getTimestamp(3).toInstant(), rs.getTimestamp(4).toInstant()),
                owner.storageId(), clock.instant());
    }

    long append(Owner owner, String conversationId, String generation, long expectedRevision, String question,
            String answer) {
        String ownerId = owner.storageId();
        Instant now = clock.instant();
        return transactions.execute(status -> {
            int changed = jdbc.update("""
                    UPDATE MDS_ASSISTANT_CONVERSATION
                    SET revision = revision + 1, updated_at = ?, expires_at = ?, title = COALESCE(title, ?)
                    WHERE owner_id = ? AND conversation_id = ? AND generation = ? AND revision = ? AND expires_at > ?
                    """, now, now.plus(retention), question, ownerId, conversationId, generation, expectedRevision,
                    now);
            if (changed != 1) {
                throw new ConcurrentModificationException("conversation changed or expired; reload before retrying");
            }
            int turn = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM MDS_ASSISTANT_CONVERSATION_TURN
                    WHERE owner_id = ? AND conversation_id = ?
                    """, Integer.class, ownerId, conversationId);
            jdbc.update("""
                    INSERT INTO MDS_ASSISTANT_CONVERSATION_TURN
                        (owner_id, conversation_id, turn_number, question, answer, occurred_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, ownerId, conversationId, turn, question, answer, now);
            return expectedRevision + 1;
        });
    }

    boolean delete(Owner owner, String conversationId) {
        validateId(conversationId);
        return transactions.execute(status -> {
            String ownerId = owner.storageId();
            deleteTurns(ownerId, conversationId);
            return jdbc.update("DELETE FROM MDS_ASSISTANT_CONVERSATION WHERE owner_id = ? AND conversation_id = ?",
                    ownerId, conversationId) == 1;
        });
    }

    int deleteAll(Owner owner) {
        return transactions.execute(status -> {
            String ownerId = owner.storageId();
            jdbc.update("DELETE FROM MDS_ASSISTANT_CONVERSATION_TURN WHERE owner_id = ?", ownerId);
            return jdbc.update("DELETE FROM MDS_ASSISTANT_CONVERSATION WHERE owner_id = ?", ownerId);
        });
    }

    int purgeExpired() {
        return transactions.execute(status -> {
            Instant now = clock.instant();
            jdbc.update("""
                    DELETE FROM MDS_ASSISTANT_CONVERSATION_TURN
                    WHERE EXISTS (
                        SELECT 1 FROM MDS_ASSISTANT_CONVERSATION c
                        WHERE c.owner_id = MDS_ASSISTANT_CONVERSATION_TURN.owner_id
                            AND c.conversation_id = MDS_ASSISTANT_CONVERSATION_TURN.conversation_id
                            AND c.expires_at <= ?)
                    """, now);
            return jdbc.update("DELETE FROM MDS_ASSISTANT_CONVERSATION WHERE expires_at <= ?", now);
        });
    }

    private void deleteTurns(String ownerId, String conversationId) {
        jdbc.update("DELETE FROM MDS_ASSISTANT_CONVERSATION_TURN WHERE owner_id = ? AND conversation_id = ?", ownerId,
                conversationId);
    }

    static void validateId(String id) {
        try {
            if (!java.util.UUID.fromString(Objects.requireNonNull(id, "conversationId")).toString().equals(id)) {
                throw new IllegalArgumentException("invalid conversation ID");
            }
        }
        catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("invalid conversation ID", error);
        }
    }

    record Owner(String issuer, String subject) {
        Owner {
            if (issuer == null || issuer.isBlank() || subject == null || subject.isBlank()) {
                throw new IllegalArgumentException("conversation owner requires issuer and subject");
            }
        }

        private String storageId() {
            try {
                var digest = MessageDigest.getInstance("SHA-256");
                for (String value : List.of(issuer, subject)) {
                    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                    digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                    digest.update(bytes);
                }
                return HexFormat.of().formatHex(digest.digest());
            }
            catch (NoSuchAlgorithmException error) {
                throw new IllegalStateException("SHA-256 is unavailable", error);
            }
        }
    }

    record Turn(String question, String answer, Instant occurredAt) {
    }

    record Snapshot(String generation, long revision, List<Turn> turns) {
        Snapshot {
            turns = List.copyOf(turns);
        }

        static Snapshot empty() {
            return new Snapshot("", 0, List.of());
        }
    }

    record Conversation(String id, String title, Instant createdAt, Instant updatedAt) {
    }

    private record ConversationState(String generation, long revision, Instant expiresAt) {
    }

}
