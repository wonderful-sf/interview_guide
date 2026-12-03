ALTER TABLE assistant_sessions
    ADD COLUMN pending_interrupt_json TEXT;

ALTER TABLE assistant_turns
    ADD COLUMN intent VARCHAR(32) NOT NULL DEFAULT 'GENERAL_CHAT',
    ADD COLUMN cards_json TEXT;

-- 助手可以用没有文件 ID 的在线简历出题，按账号保护会话和题目快照。
ALTER TABLE interview_sessions
    ADD COLUMN account_id BIGINT REFERENCES hireu_accounts(id) ON DELETE CASCADE;

CREATE INDEX idx_interview_account_created
    ON interview_sessions (account_id, created_at DESC) WHERE account_id IS NOT NULL;
