-- 旧简历没有上传者记录，保留文件和分析历史，由重新上传的文件建立账号归属。
ALTER TABLE resumes
    ADD COLUMN account_id BIGINT REFERENCES hireu_accounts(id) ON DELETE SET NULL,
    DROP CONSTRAINT idx_resume_hash;
CREATE UNIQUE INDEX idx_resumes_account_hash ON resumes (account_id, file_hash)
    WHERE account_id IS NOT NULL;

-- 保留发送时的原文件，聊天记录可独立于简历管理继续下载附件。
CREATE TABLE hireu_shared_resume_files (
    conversation_id BIGINT PRIMARY KEY REFERENCES hireu_conversations(id) ON DELETE CASCADE,
    filename VARCHAR(255) NOT NULL,
    contents BYTEA NOT NULL CHECK (octet_length(contents) BETWEEN 1 AND 10485760)
);
