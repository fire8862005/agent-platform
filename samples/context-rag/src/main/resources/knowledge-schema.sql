CREATE TABLE IF NOT EXISTS sample_knowledge_release (
    tenant text NOT NULL,
    version text NOT NULL,
    fingerprint text NOT NULL,
    embedding_profile text NOT NULL,
    PRIMARY KEY (tenant, version)
);

CREATE TABLE IF NOT EXISTS sample_knowledge_active (
    tenant text PRIMARY KEY,
    version text NOT NULL,
    FOREIGN KEY (tenant, version) REFERENCES sample_knowledge_release (tenant, version)
);
