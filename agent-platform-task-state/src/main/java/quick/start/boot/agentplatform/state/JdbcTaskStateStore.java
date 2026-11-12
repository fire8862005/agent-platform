package quick.start.boot.agentplatform.state;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import java.util.Objects;

/** 显式启用的 JDBC 适配；DDL 由应用迁移，不自动创建表。 */
public final class JdbcTaskStateStore<S> implements TaskStateStore<S> {

    private final JdbcTemplate jdbc;

    private final ObjectMapper json;

    private final Class<S> type;

    public JdbcTaskStateStore(JdbcTemplate jdbc, ObjectMapper json, Class<S> type) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.json = Objects.requireNonNull(json, "json").copy();
        this.type = Objects.requireNonNull(type, "type");
    }

    public TaskSnapshot<S> create(TaskKey key, S state) {
        String payload = encode(Objects.requireNonNull(state, "state"));
        try {
            jdbc.update(
                    "INSERT INTO AGENT_TASK_STATE (tenant_id, subject_id, task_id, revision, state_json) VALUES (?, ?, ?, 0, ?)",
                    key.tenant(), key.subject(), key.taskId(), payload);
        }
        catch (DuplicateKeyException existing) {
            // 重复创建不覆盖已有约束；其他数据库错误原样传播。
        }
        return load(key);
    }

    public TaskSnapshot<S> load(TaskKey key) {
        return jdbc.queryForObject(
                "SELECT revision, state_json FROM AGENT_TASK_STATE WHERE tenant_id = ? AND subject_id = ? AND task_id = ?",
                (row, index) -> new TaskSnapshot<>(row.getLong("revision"), decode(row.getString("state_json"))),
                key.tenant(), key.subject(), key.taskId());
    }

    public TaskSnapshot<S> save(TaskKey key, StateUpdate<S> update) {
        String payload = encode(update.state());
        int changed = jdbc.update(
                "UPDATE AGENT_TASK_STATE SET revision = revision + 1, state_json = ? WHERE tenant_id = ? AND subject_id = ? AND task_id = ? AND revision = ?",
                payload, key.tenant(), key.subject(), key.taskId(), update.expectedVersion());
        if (changed != 1)
            throw new OptimisticLockingFailureException("task state changed or is unavailable");
        return new TaskSnapshot<>(update.expectedVersion() + 1, decode(payload));
    }

    private String encode(S value) {
        try {
            String payload = json.writeValueAsString(value);
            decode(payload);
            return payload;
        }
        catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            throw new IllegalArgumentException("state cannot be serialized", error);
        }
    }

    private S decode(String payload) {
        try {
            return Objects.requireNonNull(json.readValue(payload, type), "decoded state");
        }
        catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            throw new IllegalStateException("stored task state cannot be decoded", error);
        }
    }

}
