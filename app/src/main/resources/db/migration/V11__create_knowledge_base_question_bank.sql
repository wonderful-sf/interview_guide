CREATE TABLE knowledge_base_questions (
    id BIGSERIAL PRIMARY KEY,
    knowledge_base_id BIGINT NOT NULL REFERENCES knowledge_bases(id) ON DELETE CASCADE,
    skill_id VARCHAR(64) NOT NULL DEFAULT 'knowledge-base',
    difficulty VARCHAR(16) NOT NULL CHECK(difficulty IN ('junior','mid','senior')),
    type VARCHAR(64), category VARCHAR(64) NOT NULL,
    question TEXT NOT NULL, topic_summary VARCHAR(300), reference_answer TEXT,
    key_points_json TEXT NOT NULL DEFAULT '[]', scoring_rubric TEXT,
    follow_ups_json TEXT NOT NULL DEFAULT '[]', source_context TEXT,
    kb_content_hash VARCHAR(64),
    status VARCHAR(20) NOT NULL CHECK(status IN ('DRAFT','ACTIVE','ARCHIVED','STALE')),
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_kb_question_scope ON knowledge_base_questions(knowledge_base_id,status,difficulty,category);
ALTER TABLE knowledge_bases
    ADD COLUMN question_gen_status VARCHAR(16) NOT NULL DEFAULT 'NONE',
    ADD COLUMN question_gen_task_id VARCHAR(36),
    ADD COLUMN question_gen_attempt_id VARCHAR(36),
    ADD COLUMN question_gen_config TEXT,
    ADD COLUMN question_gen_error TEXT,
    ADD COLUMN question_gen_message TEXT,
    ADD COLUMN question_gen_saved_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN question_gen_skipped_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN question_gen_recovery_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN question_gen_updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP;
CREATE INDEX idx_kb_question_gen_recovery ON knowledge_bases(question_gen_status,question_gen_updated_at);
