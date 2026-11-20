ALTER TABLE hireu_conversations
    ADD COLUMN resume_snapshot_json JSONB,
    ADD CONSTRAINT ck_hireu_conversation_resume_snapshot
        CHECK (resume_snapshot_json IS NULL OR jsonb_typeof(resume_snapshot_json) = 'object');
