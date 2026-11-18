package quick.start.boot.agentplatform.state;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** JDBC adapter for durable task interactions and replayable lifecycle events. */
public final class JdbcTaskRunStore<S> implements TaskRunStore<S> {

    private static final int MAX_EVENT_PAGE_SIZE = 1000;

    private final JdbcTemplate jdbc;

    private final ObjectMapper json;

    private final Class<S> type;

    private final Clock clock;

    private final TransactionTemplate transactions;

    public JdbcTaskRunStore(JdbcTemplate jdbc, ObjectMapper json, Class<S> type) {
        this(jdbc, json, type, Clock.systemUTC());
    }

    public JdbcTaskRunStore(JdbcTemplate jdbc, ObjectMapper json, Class<S> type, Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.json = Objects.requireNonNull(json, "json");
        this.type = Objects.requireNonNull(type, "type");
        this.clock = Objects.requireNonNull(clock, "clock");
        var dataSource = Objects.requireNonNull(jdbc.getDataSource(), "jdbc dataSource");
        transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @Override
    public TaskRunSnapshot<S> create(TaskKey key, S initialState, String eventId) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(initialState, "initialState");
        requireEventId(eventId);
        String stateJson = encode(initialState);
        String digest = digest("create", eventId, stateJson);
        try {
            return transactions.execute(status -> {
                jdbc.update("""
                        INSERT INTO AGENT_TASK_RUN
                            (tenant_id, subject_id, task_id, revision, event_cursor, status, state_json,
                             pending_type, pending_id, pending_prompt)
                        VALUES (?, ?, ?, 0, 1, 'CREATED', ?, NULL, NULL, NULL)
                        """, key.tenant(), key.subject(), key.taskId(), stateJson);
                insertEvent(key, new TaskRunEvent(1, eventId, "TASK_CREATED", "", 0, clock.instant()), digest);
                return new TaskRunSnapshot<>(0, 1, TaskRunStatus.CREATED, decode(stateJson), null);
            });
        }
        catch (DuplicateKeyException existing) {
            return load(key);
        }
    }

    @Override
    public TaskRunSnapshot<S> load(TaskKey key) {
        Objects.requireNonNull(key, "key");
        return jdbc.queryForObject("""
                SELECT revision, event_cursor, status, state_json, pending_type, pending_id, pending_prompt
                FROM AGENT_TASK_RUN
                WHERE tenant_id = ? AND subject_id = ? AND task_id = ?
                """, (row, index) -> {
            var status = TaskRunStatus.valueOf(row.getString("status"));
            String pendingType = row.getString("pending_type");
            TaskRunInteraction interaction = pendingType == null ? null
                    : new TaskRunInteraction(TaskRunInteraction.Type.valueOf(pendingType), row.getString("pending_id"),
                            row.getString("pending_prompt"));
            return new TaskRunSnapshot<>(row.getLong("revision"), row.getLong("event_cursor"), status,
                    decode(row.getString("state_json")), interaction);
        }, key.tenant(), key.subject(), key.taskId());
    }

    @Override
    public TaskRunSnapshot<S> transition(TaskKey key, TaskRunCommand<S> command) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(command, "command");
        String stateJson = encode(command.state());
        String digest = commandDigest(command, stateJson);
        try {
            return transactions.execute(status -> {
                var prior = findEvent(key, command.eventId());
                if (prior != null)
                    return replayOrReject(key, prior, digest);

                var current = load(key);
                if (current.version() != command.expectedVersion())
                    throw new OptimisticLockingFailureException("task run version changed");
                if (!current.status().canTransitionTo(command.status()))
                    throw new IllegalArgumentException("invalid task run status transition");

                long nextVersion = Math.addExact(current.version(), 1);
                long nextCursor = Math.addExact(current.eventCursor(), 1);
                var interaction = command.pendingInteraction();
                int changed = jdbc.update("""
                        UPDATE AGENT_TASK_RUN
                        SET revision = ?, event_cursor = ?, status = ?, state_json = ?,
                            pending_type = ?, pending_id = ?, pending_prompt = ?
                        WHERE tenant_id = ? AND subject_id = ? AND task_id = ?
                            AND revision = ? AND event_cursor = ?
                        """, nextVersion, nextCursor, command.status().name(), stateJson,
                        interaction == null ? null : interaction.type().name(),
                        interaction == null ? null : interaction.id(),
                        interaction == null ? null : interaction.prompt(), key.tenant(), key.subject(), key.taskId(),
                        command.expectedVersion(), current.eventCursor());
                if (changed != 1)
                    throw new OptimisticLockingFailureException("task run version changed");

                insertEvent(key, new TaskRunEvent(nextCursor, command.eventId(), command.eventType(),
                        command.eventPayload(), nextVersion, clock.instant()), digest);
                return new TaskRunSnapshot<>(nextVersion, nextCursor, command.status(), decode(stateJson), interaction);
            });
        }
        catch (OptimisticLockingFailureException concurrentUpdate) {
            String prior = findEvent(key, command.eventId());
            if (prior == null)
                throw concurrentUpdate;
            return replayOrReject(key, prior, digest);
        }
    }

    @Override
    public List<TaskRunEvent> eventsAfter(TaskKey key, long cursor, int limit) {
        Objects.requireNonNull(key, "key");
        if (cursor < 0)
            throw new IllegalArgumentException("cursor must not be negative");
        if (limit < 1 || limit > MAX_EVENT_PAGE_SIZE)
            throw new IllegalArgumentException("limit must be in [1, 1000]");
        load(key);
        return jdbc.query("""
                SELECT event_cursor, event_id, event_type, event_payload, resulting_version, occurred_at
                FROM AGENT_TASK_RUN_EVENT
                WHERE tenant_id = ? AND subject_id = ? AND task_id = ? AND event_cursor > ?
                ORDER BY event_cursor ASC LIMIT ?
                """,
                (row, index) -> new TaskRunEvent(row.getLong("event_cursor"), row.getString("event_id"),
                        row.getString("event_type"), row.getString("event_payload"), row.getLong("resulting_version"),
                        Instant.parse(row.getString("occurred_at"))),
                key.tenant(), key.subject(), key.taskId(), cursor, limit);
    }

    private void insertEvent(TaskKey key, TaskRunEvent event, String digest) {
        jdbc.update("""
                INSERT INTO AGENT_TASK_RUN_EVENT
                    (tenant_id, subject_id, task_id, event_cursor, event_id, event_type, event_payload,
                    resulting_version, request_digest, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, key.tenant(), key.subject(), key.taskId(), event.cursor(), event.eventId(), event.eventType(),
                event.payload(), event.resultingVersion(), digest, event.occurredAt().toString());
    }

    private String findEvent(TaskKey key, String eventId) {
        var digests = jdbc.query("""
                SELECT request_digest FROM AGENT_TASK_RUN_EVENT
                WHERE tenant_id = ? AND subject_id = ? AND task_id = ? AND event_id = ?
                """, (row, index) -> row.getString("request_digest"), key.tenant(), key.subject(), key.taskId(),
                eventId);
        return digests.isEmpty() ? null : digests.getFirst();
    }

    private TaskRunSnapshot<S> replayOrReject(TaskKey key, String priorDigest, String requestDigest) {
        if (!priorDigest.equals(requestDigest))
            throw new IllegalArgumentException("eventId is already used for a different task update");
        return load(key);
    }

    private String encode(S value) {
        try {
            String payload = json.writeValueAsString(value);
            decode(payload);
            return payload;
        }
        catch (JacksonException error) {
            throw new IllegalArgumentException("task run state cannot be serialized", error);
        }
    }

    private S decode(String payload) {
        try {
            return Objects.requireNonNull(json.readValue(payload, type), "decoded task run state");
        }
        catch (JacksonException error) {
            throw new IllegalStateException("stored task run state cannot be decoded", error);
        }
    }

    private static String commandDigest(TaskRunCommand<?> command, String stateJson) {
        var interaction = command.pendingInteraction();
        return digest(Long.toString(command.expectedVersion()), command.status().name(), stateJson,
                interaction == null ? "" : interaction.type().name(), interaction == null ? "" : interaction.id(),
                interaction == null ? "" : interaction.prompt(), command.eventId(), command.eventType(),
                command.eventPayload());
    }

    private static String digest(String... values) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (String value : values) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        }
        catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static void requireEventId(String eventId) {
        if (eventId == null || eventId.isBlank() || eventId.length() > 128)
            throw new IllegalArgumentException("eventId must contain 1..128 characters");
    }

}
