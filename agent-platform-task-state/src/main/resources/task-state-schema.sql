-- H2 验证用参考 DDL；生产通过应用迁移工具管理，并按目标数据库验证。
CREATE TABLE IF NOT EXISTS AGENT_TASK_STATE (
    tenant_id VARCHAR(128) NOT NULL,
    subject_id VARCHAR(128) NOT NULL,
    task_id VARCHAR(128) NOT NULL,
    revision BIGINT NOT NULL,
    state_json TEXT NOT NULL,
    PRIMARY KEY (tenant_id, subject_id, task_id)
);
