package quick.start.boot.agentplatform.conversation;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** 基于已授权会话的完整文本轮次存储。 */
public interface ConversationHistoryStore {

    /** 显式创建空会话。重复创建由存储拒绝。 */
    Version create(Key key);

    /** 原子读取会话版本和近期轮次。轮次按时间正序返回。 */
    Snapshot recent(Key key, int limit);

    /** 从观测到的版本向前分页，按轮次号降序返回。第一页传入空游标。 */
    List<Turn> history(Key key, Version observed, Optional<Long> before, int limit);

    /** 查询指定会话代次内已提交的轮次。 */
    Optional<Turn> find(Key key, UUID generation, UUID turnId);

    /** 比较版本后原子追加一个轮次。轮次 ID 在同一代次中唯一。 */
    Turn append(Key key, Version expected, UUID turnId, String question, String answer);

    /** 按代次删除会话和全部轮次。 */
    boolean delete(Key key, UUID generation);

    record Key(String namespace, String tenant, String subject, String conversationId) {

        public Key {
            validate(namespace, "namespace");
            validate(tenant, "tenant");
            validate(subject, "subject");
            validate(conversationId, "conversationId");
        }

        private static void validate(String value, String field) {
            if (value == null || value.isBlank() || value.length() > 512
                    || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
                throw new IllegalArgumentException("invalid conversation " + field);
            }
        }

    }

    record Version(UUID generation, long revision) {

        public Version {
            Objects.requireNonNull(generation, "generation");
            if (revision < 0) {
                throw new IllegalArgumentException("revision must not be negative");
            }
        }

    }

    record Snapshot(Version version, List<Turn> turns) {

        public Snapshot {
            Objects.requireNonNull(version, "version");
            turns = List.copyOf(turns);
        }

    }

    record Turn(UUID id, long revision, String question, String answer, Instant occurredAt) {

        public Turn {
            Objects.requireNonNull(id, "id");
            if (revision < 1) {
                throw new IllegalArgumentException("turn revision must be positive");
            }
            Objects.requireNonNull(question, "question");
            Objects.requireNonNull(answer, "answer");
            Objects.requireNonNull(occurredAt, "occurredAt");
        }

    }

    class Conflict extends java.util.ConcurrentModificationException {

        public Conflict() {
            super("conversation changed or is unavailable");
        }

    }

    class NotFound extends java.util.NoSuchElementException {

        public NotFound() {
            super("conversation is unavailable");
        }

    }

}
