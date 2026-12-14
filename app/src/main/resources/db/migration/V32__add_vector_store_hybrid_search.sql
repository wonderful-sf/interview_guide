-- 保持既有 1024 维 embedding 不变；关键词通道无需额外分词扩展即可使用。
CREATE INDEX idx_vector_content_fts
    ON vector_store USING gin (to_tsvector('simple', content))
    WHERE NOT (metadata ? 'kb_vector_job_id');

-- 部分托管环境禁止安装扩展，保留全文/关键词检索并跳过可选加速。
DO $$
BEGIN
    BEGIN
        CREATE EXTENSION IF NOT EXISTS pg_trgm WITH SCHEMA public;
    EXCEPTION
        WHEN insufficient_privilege OR undefined_file OR feature_not_supported THEN
            RAISE NOTICE 'pg_trgm unavailable; hybrid search will use the full-text index';
    END;
    -- 只在扩展操作符类确实位于 public 时创建 public 索引；已有扩展不会被迁移移动。
    IF EXISTS (
        SELECT 1
        FROM pg_extension e
        JOIN pg_namespace n ON n.oid = e.extnamespace
        WHERE e.extname = 'pg_trgm' AND n.nspname = 'public'
    ) THEN
        CREATE INDEX idx_vector_content_trgm
            ON vector_store USING gin (content public.gin_trgm_ops)
            WHERE NOT (metadata ? 'kb_vector_job_id');
    ELSE
        RAISE NOTICE 'pg_trgm is unavailable in public schema; skipping optional trigram index';
    END IF;
END $$;
