CREATE TABLE llm_embedding_settings (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    base_url VARCHAR(1000) NOT NULL,
    api_key_nonce TEXT NOT NULL,
    api_key_ciphertext TEXT NOT NULL,
    model VARCHAR(200) NOT NULL
);

-- 保留正在使用的向量空间与加密凭据。V8 的向量列固定为 1024 维。
INSERT INTO llm_embedding_settings (id, base_url, api_key_nonce, api_key_ciphertext, model)
SELECT 1, p.base_url, p.api_key_nonce, p.api_key_ciphertext, p.embedding_model
FROM llm_global_settings s
JOIN llm_providers p ON p.id = s.default_embedding_provider_id;

ALTER TABLE llm_global_settings DROP COLUMN default_embedding_provider_id;
ALTER TABLE llm_providers DROP COLUMN embedding_model;
ALTER TABLE llm_providers DROP COLUMN embedding_dimensions;
ALTER TABLE llm_providers DROP COLUMN supports_embedding;
