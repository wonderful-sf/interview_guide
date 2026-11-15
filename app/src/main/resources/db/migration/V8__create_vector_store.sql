-- 与当前实测的 Embedding 输出维度保持一致，结构统一交给 Flyway 管理。
CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public;

CREATE TABLE vector_store (
    id UUID PRIMARY KEY,
    content TEXT NOT NULL,
    metadata JSONB NOT NULL,
    embedding public.vector(1024) NOT NULL
);

CREATE INDEX spring_ai_vector_index
    ON vector_store USING hnsw (embedding public.vector_cosine_ops);
CREATE INDEX idx_vector_kb_id ON vector_store ((metadata->>'kb_id'));
CREATE INDEX idx_vector_job_id ON vector_store ((metadata->>'kb_vector_job_id'));
CREATE INDEX idx_vector_source_kb_id ON vector_store ((metadata->>'source_kb_id'));
