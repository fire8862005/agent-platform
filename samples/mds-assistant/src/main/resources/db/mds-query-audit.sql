CREATE TABLE IF NOT EXISTS MDS_ASSISTANT_QUERY_AUDIT (
    request_id VARCHAR(36) PRIMARY KEY,
    actor VARCHAR(64),
    occurred_at TIMESTAMP NOT NULL,
    intent VARCHAR(32),
    capability VARCHAR(128),
    outcome VARCHAR(16) NOT NULL,
    source VARCHAR(512),
    result_count INTEGER,
    duration_ms BIGINT NOT NULL,
    error_code VARCHAR(64)
);
