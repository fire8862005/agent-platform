package quick.start.boot.agentplatform.state;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import quick.start.boot.agentplatform.core.StructuredDigests;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 通过 JDBC 持久化任务交互及可供回放的生命周期事件。
 */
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
                return new TaskRunSnapshot<>(0, 1, TaskRunStatus.CREATED, decode(stateJson), null, null);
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
                SELECT revision, event_cursor, status, state_json, pending_type, pending_id, pending_prompt,
                    lease_owner, lease_token, lease_expires_at
                FROM AGENT_TASK_RUN
                WHERE tenant_id = ? AND subject_id = ? AND task_id = ?
                """, (row, index) -> {
            var status = TaskRunStatus.valueOf(row.getString("status"));
            String pendingType = row.getString("pending_type");
            TaskRunInteraction interaction = pendingType == null ? null
                    : new TaskRunInteraction(TaskRunInteraction.Type.valueOf(pendingType), row.getString("pending_id"),
                            row.getString("pending_prompt"));
            String token = row.getString("lease_token");
            var lease = token == null ? null : new TaskRunLease(row.getString("lease_owner"), token,
                    Instant.ofEpochMilli(row.getLong("lease_expires_at")));
            return new TaskRunSnapshot<>(row.getLong("revision"), row.getLong("event_cursor"), status,
                    decode(row.getString("state_json")), interaction, lease);
        }, key.tenant(), key.subject(), key.taskId());
    }

    @Override
    public TaskRunSnapshot<S> transition(TaskKey key, TaskRunCommand<S> command) {
        return transition(key, command, null, false);
    }

    private TaskRunSnapshot<S> transition(TaskKey key, TaskRunCommand<S> command, TaskRunLease claim,
            boolean recovery) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(command, "command");
        String stateJson = encode(command.state());
        String digest = commandDigest(command, stateJson);
        try {
            return transactions.execute(status -> {
                var replay = replayBatch(key, command, digest, claim);
                if (replay != null)
                    return replay;
                var current = load(key);
                if (current.version() != command.expectedVersion())
                    throw new OptimisticLockingFailureException("task run version changed");
                requireLease(current, command.leaseToken(), claim, recovery);
                if (!current.status().canTransitionTo(command.status()))
                    throw new IllegalArgumentException("invalid task run status transition");

                return commitTransition(key, command, stateJson, digest, current, claim, recovery);
            });
        }
        catch (OptimisticLockingFailureException concurrentUpdate) {
            if (claim != null)
                throw concurrentUpdate;
            String prior = findEvent(key, command.events().getFirst().eventId());
            if (prior == null)
                throw concurrentUpdate;
            return replayOrReject(key, prior, digest);
        }
    }

    private TaskRunSnapshot<S> replayBatch(TaskKey key, TaskRunCommand<S> command, String digest, TaskRunLease claim) {
        for (var event : command.events()) {
            String prior = findEvent(key, event.eventId());
            if (prior == null)
                continue;
            if (claim != null)
                throw new OptimisticLockingFailureException("lease claim was already consumed");
            String first = findEvent(key, command.events().getFirst().eventId());
            if (first == null)
                throw new IllegalArgumentException("eventId is already used for a different task update");
            return replayOrReject(key, first, digest);
        }
        return null;
    }

    private TaskRunSnapshot<S> commitTransition(TaskKey key, TaskRunCommand<S> command, String stateJson, String digest,
            TaskRunSnapshot<S> current, TaskRunLease claim, boolean recovery) {
        long nextVersion = Math.addExact(current.version(), 1);
        long nextCursor = Math.addExact(current.eventCursor(), command.events().size());
        var interaction = command.pendingInteraction();
        var lease = resultingLease(current, command.status(), claim);
        String expectedToken = current.lease() == null ? null : current.lease().token();
        long now = clock.millis();
        int changed = jdbc.update("""
                UPDATE AGENT_TASK_RUN
                SET revision = ?, event_cursor = ?, status = ?, state_json = ?,
                    pending_type = ?, pending_id = ?, pending_prompt = ?,
                    lease_owner = ?, lease_token = ?,
                    lease_expires_at = CASE WHEN lease_token = ? THEN lease_expires_at ELSE ? END
                WHERE tenant_id = ? AND subject_id = ? AND task_id = ?
                    AND revision = ? AND event_cursor = ?
                    AND ((? = TRUE AND lease_token IS NULL) OR lease_token = ?)
                    AND (? = TRUE OR (? = TRUE AND lease_expires_at <= ?)
                        OR (? = FALSE AND lease_expires_at > ?))
                """, nextVersion, nextCursor, command.status().name(), stateJson,
                nullable(interaction, value -> value.type().name()), nullable(interaction, TaskRunInteraction::id),
                nullable(interaction, TaskRunInteraction::prompt), nullable(lease, TaskRunLease::owner),
                nullable(lease, TaskRunLease::token), nullable(lease, TaskRunLease::token),
                nullable(lease, value -> value.expiresAt().toEpochMilli()), key.tenant(), key.subject(), key.taskId(),
                command.expectedVersion(), current.eventCursor(), expectedToken == null, expectedToken,
                expectedToken == null, recovery, now, recovery, now);
        if (changed != 1)
            throw new OptimisticLockingFailureException("task run version changed");

        long cursor = current.eventCursor();
        var occurredAt = clock.instant();
        for (var event : command.events())
            insertEvent(key, new TaskRunEvent(++cursor, event.eventId(), event.eventType(), event.payload(),
                    nextVersion, occurredAt), digest);
        return load(key);
    }

    private TaskRunLease resultingLease(TaskRunSnapshot<S> current, TaskRunStatus status, TaskRunLease claim) {
        if (status != TaskRunStatus.RUNNING)
            return null;
        return claim == null ? current.lease() : claim;
    }

    private static <T> Object nullable(T value, Function<T, ?> column) {
        return value == null ? null : column.apply(value);
    }

    @Override
    public TaskRunSnapshot<S> claim(TaskKey key, TaskRunCommand<S> command, String owner, Duration lifetime) {
        Objects.requireNonNull(command, "command");
        if (command.status() != TaskRunStatus.RUNNING || command.leaseToken() != null)
            throw new IllegalArgumentException("lease claim requires an unleased RUNNING command");
        var lease = new TaskRunLease(owner, UUID.randomUUID().toString(), expiry(lifetime));
        return transition(key, command, lease, false);
    }

    @Override
    public TaskRunLease renew(TaskKey key, String token, Duration lifetime) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(token, "token");
        var expiresAt = expiry(lifetime);
        return transactions.execute(transaction -> {
            int changed = jdbc.update("""
                    UPDATE AGENT_TASK_RUN SET lease_expires_at = ?
                    WHERE tenant_id = ? AND subject_id = ? AND task_id = ?
                        AND status = 'RUNNING' AND lease_token = ? AND lease_expires_at > ?
                        AND lease_expires_at <= ?
                    """, expiresAt.toEpochMilli(), key.tenant(), key.subject(), key.taskId(), token, clock.millis(),
                    expiresAt.toEpochMilli());
            if (changed != 1)
                throw new OptimisticLockingFailureException("task run lease expired or changed");
            return load(key).lease();
        });
    }

    @Override
    public List<ExpiredRun<S>> expiredRuns(String tenant, String subject, int limit) {
        new TaskKey(tenant, subject, "lease-scan");
        if (limit < 1 || limit > MAX_EVENT_PAGE_SIZE)
            throw new IllegalArgumentException("limit must be in [1, 1000]");
        return transactions.execute(transaction -> {
            var keys = jdbc.query("""
                    SELECT task_id FROM AGENT_TASK_RUN
                    WHERE tenant_id = ? AND subject_id = ? AND status = 'RUNNING'
                        AND lease_expires_at <= ? ORDER BY lease_expires_at, task_id LIMIT ?
                    """, (row, index) -> new TaskKey(tenant, subject, row.getString("task_id")), tenant, subject,
                    clock.millis(), limit);
            return keys.stream()
                .map(key -> new ExpiredRun<>(key, load(key)))
                .filter(run -> run.snapshot().lease() != null
                        && !run.snapshot().lease().expiresAt().isAfter(clock.instant()))
                .toList();
        });
    }

    @Override
    public TaskRunSnapshot<S> recover(TaskKey key, TaskRunCommand<S> decision) {
        Objects.requireNonNull(decision, "decision");
        if (decision.status() != TaskRunStatus.WAITING_FOR_INPUT
                && decision.status() != TaskRunStatus.WAITING_FOR_APPROVAL && decision.status() != TaskRunStatus.FAILED
                && decision.status() != TaskRunStatus.CANCELLED)
            throw new IllegalArgumentException("recovery must park, fail, or cancel the interrupted run");
        return transition(key, decision, null, true);
    }

    private Instant expiry(Duration lifetime) {
        Objects.requireNonNull(lifetime, "lifetime");
        if (lifetime.toMillis() < 1)
            throw new IllegalArgumentException("lease lifetime must be at least one millisecond");
        return Instant.ofEpochMilli(Math.addExact(clock.millis(), lifetime.toMillis()));
    }

    private void requireLease(TaskRunSnapshot<S> current, String token, TaskRunLease claim, boolean recovery) {
        var lease = current.lease();
        if (claim != null && current.status() == TaskRunStatus.RUNNING)
            throw new OptimisticLockingFailureException("task run is already running");
        if (lease == null) {
            if (token != null || recovery)
                throw new OptimisticLockingFailureException("task run has no matching lease");
            return;
        }
        boolean expired = !lease.expiresAt().isAfter(clock.instant());
        if (!lease.token().equals(token) || expired != recovery || claim != null)
            throw new OptimisticLockingFailureException("task run lease expired or changed");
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
        var values = new ArrayList<>(List.of(Long.toString(command.expectedVersion()), command.status().name(),
                stateJson, interaction == null ? "" : interaction.type().name(),
                interaction == null ? "" : interaction.id(), interaction == null ? "" : interaction.prompt(),
                Objects.requireNonNullElse(command.leaseToken(), "")));
        for (var event : command.events()) {
            values.add(event.eventId());
            values.add(event.eventType());
            values.add(event.payload());
        }
        return digest(values.toArray(String[]::new));
    }

    private static String digest(String... values) {
        return StructuredDigests.sha256Hex(values);
    }

    private static void requireEventId(String eventId) {
        if (eventId == null || eventId.isBlank() || eventId.length() > 128)
            throw new IllegalArgumentException("eventId must contain 1..128 characters");
    }

}
