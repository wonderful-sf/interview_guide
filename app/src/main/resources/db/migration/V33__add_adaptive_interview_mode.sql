-- 自适应面试元数据；旧记录由默认值兼容为固定题模式。
ALTER TABLE interview_sessions
    ADD COLUMN IF NOT EXISTS mode VARCHAR(24) NOT NULL DEFAULT 'STATIC',
    ADD COLUMN IF NOT EXISTS adaptive_state_json TEXT,
    ADD COLUMN IF NOT EXISTS adaptive_report_json TEXT,
    ADD COLUMN IF NOT EXISTS adaptive_turn INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS adaptive_last_turn_id VARCHAR(64),
    ADD COLUMN IF NOT EXISTS adaptive_last_turn_result_json TEXT,
    ADD COLUMN IF NOT EXISTS adaptive_turn_status VARCHAR(16) NOT NULL DEFAULT 'IDLE';
ALTER TABLE interview_sessions
    ADD COLUMN IF NOT EXISTS adaptive_claimed_turn_id VARCHAR(64);

CREATE INDEX IF NOT EXISTS idx_interview_sessions_mode_status
    ON interview_sessions (mode, status, created_at DESC);
