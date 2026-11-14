-- 既有迁移保持不变；统一前端状态并记录任务执行权与超时恢复次数。
ALTER TABLE resumes
    ADD COLUMN analyze_attempt_id VARCHAR(36),
    ADD COLUMN analyze_updated_at TIMESTAMP(6),
    ADD COLUMN analyze_recovery_count INTEGER;

UPDATE resumes SET analyze_status = 'COMPLETED' WHERE analyze_status = 'SUCCESS';
UPDATE resumes SET analyze_updated_at = CURRENT_TIMESTAMP, analyze_recovery_count = 0;
CREATE INDEX idx_resumes_analysis_recovery ON resumes(analyze_status, analyze_updated_at);
