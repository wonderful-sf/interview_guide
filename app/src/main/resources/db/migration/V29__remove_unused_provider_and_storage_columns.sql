ALTER TABLE interview_sessions DROP COLUMN llm_provider;
ALTER TABLE resumes DROP COLUMN storage_url;
ALTER TABLE knowledge_bases DROP COLUMN storage_url;

UPDATE knowledge_bases
SET question_gen_config = (question_gen_config::jsonb - 'llmProvider')::text
WHERE question_gen_config::jsonb ? 'llmProvider';
