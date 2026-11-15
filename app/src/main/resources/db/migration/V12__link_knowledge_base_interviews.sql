-- 面试保留题目快照和来源编号，删除知识库不级联删除历史面试。
ALTER TABLE interview_sessions
    ADD COLUMN source_type VARCHAR(20) NOT NULL DEFAULT 'GENERAL',
    ADD COLUMN knowledge_base_id BIGINT,
    ADD COLUMN interview_category VARCHAR(64);
UPDATE interview_sessions SET source_type='RESUME' WHERE resume_id IS NOT NULL;
CREATE INDEX idx_interview_knowledge_base ON interview_sessions(knowledge_base_id,created_at DESC);
