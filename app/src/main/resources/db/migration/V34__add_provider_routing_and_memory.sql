-- Optional chat tiers; existing default routing remains unchanged until configured.
ALTER TABLE llm_global_settings
    ADD COLUMN fast_chat_provider_id VARCHAR(64) REFERENCES llm_providers(id) ON DELETE SET NULL,
    ADD COLUMN fallback_chat_provider_id VARCHAR(64) REFERENCES llm_providers(id) ON DELETE SET NULL;

-- LangGraph Postgres Store schema, pinned to langgraph-checkpoint-postgres 3.2.1.
-- Runtime only opens this pre-created schema and never invokes Store.setup().
CREATE TABLE store (
    prefix text NOT NULL,
    key text NOT NULL,
    value jsonb NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMP WITH TIME ZONE,
    ttl_minutes INT,
    PRIMARY KEY (prefix, key)
);
CREATE INDEX store_prefix_idx ON store USING btree (prefix text_pattern_ops);
CREATE INDEX idx_store_expires_at ON store (expires_at) WHERE expires_at IS NOT NULL;
CREATE TABLE store_migrations (v INTEGER PRIMARY KEY);
INSERT INTO store_migrations (v) VALUES (3);

CREATE TABLE store_vectors (
    prefix text NOT NULL,
    key text NOT NULL,
    field_name text NOT NULL,
    embedding vector(1024),
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (prefix, key, field_name),
    FOREIGN KEY (prefix, key) REFERENCES store(prefix, key) ON DELETE CASCADE
);
CREATE INDEX store_vectors_embedding_idx ON store_vectors USING hnsw (embedding vector_cosine_ops);
CREATE TABLE vector_migrations (v INTEGER PRIMARY KEY);
INSERT INTO vector_migrations (v) VALUES (2);
