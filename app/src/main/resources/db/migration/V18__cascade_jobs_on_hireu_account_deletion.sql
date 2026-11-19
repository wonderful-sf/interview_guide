ALTER TABLE hireu_jobs
    DROP CONSTRAINT hireu_jobs_hr_account_id_fkey,
    ADD CONSTRAINT hireu_jobs_hr_account_id_fkey
        FOREIGN KEY (hr_account_id) REFERENCES hireu_accounts(id) ON DELETE CASCADE;
