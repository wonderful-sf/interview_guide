ALTER TABLE knowledge_bases
    ADD COLUMN vector_attempt_id VARCHAR(36),
    ADD COLUMN vector_updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN vector_recovery_count INTEGER NOT NULL DEFAULT 0;

CREATE INDEX idx_kb_vector_recovery ON knowledge_bases (vector_status, vector_updated_at);
