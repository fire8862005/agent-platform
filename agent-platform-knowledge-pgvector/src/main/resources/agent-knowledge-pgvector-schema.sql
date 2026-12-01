CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS "${schema}"."${prefix}_vectors" (
    id uuid PRIMARY KEY,
    content text,
    metadata json,
    embedding vector(${dimensions})
);
${index_ddl}
CREATE TABLE IF NOT EXISTS "${schema}"."${prefix}_release" (
    tenant text NOT NULL,
    version text NOT NULL,
    fingerprint text NOT NULL,
    embedding_profile text NOT NULL,
    PRIMARY KEY (tenant, version)
);

CREATE TABLE IF NOT EXISTS "${schema}"."${prefix}_active" (
    tenant text PRIMARY KEY,
    version text NOT NULL,
    FOREIGN KEY (tenant, version)
        REFERENCES "${schema}"."${prefix}_release" (tenant, version)
);
