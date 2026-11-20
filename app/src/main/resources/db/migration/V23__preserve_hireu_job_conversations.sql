ALTER TABLE hireu_jobs
    ADD COLUMN deleted_at TIMESTAMP(6) WITHOUT TIME ZONE,
    ADD CONSTRAINT ck_hireu_deleted_job_closed CHECK (deleted_at IS NULL OR status = 'CLOSED');

DROP INDEX idx_hireu_conversations_candidate_updated;
DROP INDEX idx_hireu_conversations_hr_updated;

CREATE INDEX idx_hireu_conversations_candidate_updated
    ON hireu_conversations (candidate_account_id, updated_at DESC, id DESC);

CREATE INDEX idx_hireu_conversations_hr_updated
    ON hireu_conversations (hr_account_id, updated_at DESC, id DESC);

CREATE INDEX idx_hireu_messages_recent_spoken
    ON hireu_messages (conversation_id, id DESC)
    WHERE message_type IN ('TEXT', 'GREETING');
