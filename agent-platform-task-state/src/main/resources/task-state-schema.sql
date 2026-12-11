-- H2 验证用参考 DDL；生产通过应用迁移工具管理，并按目标数据库验证。
CREATE TABLE IF NOT EXISTS AGENT_TASK_STATE (
    tenant_id VARCHAR(128) NOT NULL,
    subject_id VARCHAR(128) NOT NULL,
    task_id VARCHAR(128) NOT NULL,
    revision BIGINT NOT NULL,
    state_json TEXT NOT NULL,
    PRIMARY KEY (tenant_id, subject_id, task_id)
);

CREATE TABLE IF NOT EXISTS AGENT_TASK_RUN (
    tenant_id VARCHAR(128) NOT NULL,
    subject_id VARCHAR(128) NOT NULL,
    task_id VARCHAR(128) NOT NULL,
    revision BIGINT NOT NULL,
    event_cursor BIGINT NOT NULL,
    status VARCHAR(32) NOT NULL,
    state_json TEXT NOT NULL,
    pending_type VARCHAR(32),
    pending_id VARCHAR(128),
    pending_prompt TEXT,
    lease_owner VARCHAR(128),
    lease_token VARCHAR(128),
    lease_expires_at BIGINT,
    PRIMARY KEY (tenant_id, subject_id, task_id)
);

CREATE INDEX IF NOT EXISTS AGENT_TASK_RUN_LEASE_EXPIRY
    ON AGENT_TASK_RUN (tenant_id, subject_id, status, lease_expires_at);

CREATE TABLE IF NOT EXISTS AGENT_TASK_RUN_EVENT (
    tenant_id VARCHAR(128) NOT NULL,
    subject_id VARCHAR(128) NOT NULL,
    task_id VARCHAR(128) NOT NULL,
    event_cursor BIGINT NOT NULL,
    event_id VARCHAR(128) NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    event_payload TEXT NOT NULL,
    resulting_version BIGINT NOT NULL,
    request_digest VARCHAR(64) NOT NULL,
    occurred_at VARCHAR(40) NOT NULL,
    PRIMARY KEY (tenant_id, subject_id, task_id, event_cursor),
    UNIQUE (tenant_id, subject_id, task_id, event_id)
);
