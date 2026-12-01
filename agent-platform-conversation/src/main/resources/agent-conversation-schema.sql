-- H2 验证用参考 DDL。生产环境由应用迁移工具管理。
CREATE TABLE IF NOT EXISTS AGENT_CONVERSATION (
    conversation_key VARCHAR(64) NOT NULL PRIMARY KEY,
    generation VARCHAR(36) NOT NULL,
    revision BIGINT NOT NULL,
    UNIQUE (conversation_key, generation)
);

CREATE TABLE IF NOT EXISTS AGENT_CONVERSATION_TURN (
    conversation_key VARCHAR(64) NOT NULL,
    generation VARCHAR(36) NOT NULL,
    revision BIGINT NOT NULL,
    turn_id VARCHAR(36) NOT NULL,
    question TEXT NOT NULL,
    answer TEXT NOT NULL,
    occurred_at VARCHAR(40) NOT NULL,
    PRIMARY KEY (conversation_key, generation, revision),
    UNIQUE (conversation_key, generation, turn_id),
    FOREIGN KEY (conversation_key, generation)
        REFERENCES AGENT_CONVERSATION (conversation_key, generation) ON DELETE CASCADE
);
