CREATE TABLE llm_providers (
    id VARCHAR(64) PRIMARY KEY,
    base_url VARCHAR(1000) NOT NULL,
    api_key_nonce TEXT NOT NULL,
    api_key_ciphertext TEXT NOT NULL,
    model VARCHAR(200) NOT NULL,
    embedding_model VARCHAR(200),
    embedding_dimensions INTEGER,
    supports_embedding BOOLEAN NOT NULL DEFAULT FALSE,
    temperature DOUBLE PRECISION NOT NULL DEFAULT 0.2
);
CREATE TABLE llm_global_settings (
    id INTEGER PRIMARY KEY CHECK(id=1),
    default_chat_provider_id VARCHAR(64) REFERENCES llm_providers(id),
    default_embedding_provider_id VARCHAR(64) REFERENCES llm_providers(id)
);
INSERT INTO llm_global_settings(id) VALUES(1);
-- 仅保存显式选择；空值在执行评估时使用当前默认供应商。
ALTER TABLE interview_sessions ADD COLUMN llm_provider VARCHAR(64);
