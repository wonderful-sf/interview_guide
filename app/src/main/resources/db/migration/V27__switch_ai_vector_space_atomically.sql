-- Python updates the embedding configuration in the same transaction as this operation.
-- Grant EXECUTE to the AI database role when it differs from the Flyway owner.
ALTER TABLE public.llm_global_settings ADD COLUMN vector_space_version bigint NOT NULL DEFAULT 0;

CREATE FUNCTION public.hireu_vector_attempt_active(kb_id bigint, attempt_id text)
RETURNS boolean
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
BEGIN
    PERFORM k.id FROM public.knowledge_bases k
    WHERE k.id = kb_id AND k.vector_status = 'PROCESSING' AND k.vector_attempt_id = attempt_id
    FOR SHARE;
    RETURN FOUND;
END;
$$;

REVOKE ALL ON FUNCTION public.hireu_vector_attempt_active(bigint, text) FROM PUBLIC;

CREATE FUNCTION public.hireu_reset_vector_space(rebuild boolean)
RETURNS TABLE (kb_id bigint, attempt_id text)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
BEGIN
    PERFORM k.id FROM public.knowledge_bases k ORDER BY k.id FOR UPDATE;
    IF EXISTS (
        SELECT 1 FROM public.knowledge_bases k
        WHERE k.vector_status IN ('PENDING', 'PROCESSING')
            OR k.question_gen_status IN ('QUEUED', 'PROCESSING')
    ) THEN
        RAISE EXCEPTION 'Active knowledge base tasks prevent a model switch' USING ERRCODE = 'HU001';
    END IF;

    DELETE FROM public.vector_store;
    UPDATE public.llm_global_settings SET vector_space_version = vector_space_version + 1 WHERE id = 1;

    RETURN QUERY
    UPDATE public.knowledge_bases k
    SET vector_status = CASE WHEN rebuild THEN 'PENDING' ELSE 'NOT_INDEXED' END,
        chunk_count = 0,
        vector_error = NULL,
        vector_attempt_id = CASE WHEN rebuild THEN gen_random_uuid()::text ELSE NULL END,
        vector_updated_at = CURRENT_TIMESTAMP,
        vector_recovery_count = 0
    RETURNING k.id, k.vector_attempt_id::text;
END;
$$;

REVOKE ALL ON FUNCTION public.hireu_reset_vector_space(boolean) FROM PUBLIC;
