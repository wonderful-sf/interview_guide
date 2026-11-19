ALTER TABLE hireu_accounts
    ALTER COLUMN created_at TYPE TIMESTAMP(6) WITHOUT TIME ZONE
        USING created_at AT TIME ZONE 'Asia/Shanghai',
    ALTER COLUMN updated_at TYPE TIMESTAMP(6) WITHOUT TIME ZONE
        USING updated_at AT TIME ZONE 'Asia/Shanghai';

ALTER TABLE hireu_jobs
    ALTER COLUMN created_at TYPE TIMESTAMP(6) WITHOUT TIME ZONE
        USING created_at AT TIME ZONE 'Asia/Shanghai',
    ALTER COLUMN updated_at TYPE TIMESTAMP(6) WITHOUT TIME ZONE
        USING updated_at AT TIME ZONE 'Asia/Shanghai';
