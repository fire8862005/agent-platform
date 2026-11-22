CREATE TABLE IF NOT EXISTS MDS_ASSISTANT_CONVERSATION (
    owner_id VARCHAR(64) NOT NULL,
    conversation_id VARCHAR(36) NOT NULL,
    generation VARCHAR(36) NOT NULL,
    revision BIGINT NOT NULL,
    title VARCHAR(500),
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    PRIMARY KEY (owner_id, conversation_id)
);

CREATE TABLE IF NOT EXISTS MDS_ASSISTANT_CONVERSATION_TURN (
    owner_id VARCHAR(64) NOT NULL,
    conversation_id VARCHAR(36) NOT NULL,
    turn_number INTEGER NOT NULL,
    question VARCHAR(500) NOT NULL,
    answer VARCHAR(4000) NOT NULL,
    occurred_at TIMESTAMP NOT NULL,
    PRIMARY KEY (owner_id, conversation_id, turn_number),
    FOREIGN KEY (owner_id, conversation_id)
        REFERENCES MDS_ASSISTANT_CONVERSATION (owner_id, conversation_id)
);
