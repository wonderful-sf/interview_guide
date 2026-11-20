-- 旧会话没有可核对的归属，保留数据，帐号列表和详情只读取有明确归属的会话。
ALTER TABLE rag_chat_sessions
    ADD COLUMN account_id BIGINT REFERENCES hireu_accounts(id) ON DELETE CASCADE;

DROP INDEX idx_rag_sessions_order;
CREATE INDEX idx_rag_sessions_account_order
    ON rag_chat_sessions (account_id, is_pinned DESC, updated_at DESC, id DESC);
