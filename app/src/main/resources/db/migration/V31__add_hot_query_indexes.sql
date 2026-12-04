-- 高频查询索引：仅追加，已执行的 V1～V30 不做修改。
-- 全部使用 IF NOT EXISTS，重复执行或索引已由人工补建时不会中断启动。

-- 沟通会话：首页列表按候选人/HR 归属查询，岗位维度用于「该岗位是否已沟通过」。
CREATE INDEX IF NOT EXISTS idx_hireu_conversations_hr_candidate_job
    ON hireu_conversations (hr_account_id, candidate_account_id, job_id);
CREATE INDEX IF NOT EXISTS idx_hireu_conversations_job
    ON hireu_conversations (job_id);

-- 岗位：标签检索与招聘广场发布态列表排序。
CREATE INDEX IF NOT EXISTS idx_hireu_jobs_skill_tags_gin
    ON hireu_jobs USING GIN (skill_tags);
CREATE INDEX IF NOT EXISTS idx_hireu_jobs_published_created
    ON hireu_jobs (created_at DESC, id DESC)
    WHERE status = 'PUBLISHED' AND deleted_at IS NULL;

-- 在线简历：技能标签与求职意向是简历广场和 HR 助手的主要筛选维度。
CREATE INDEX IF NOT EXISTS idx_hireu_candidate_resumes_skill_tags_gin
    ON hireu_candidate_resumes USING GIN (skill_tags);
CREATE INDEX IF NOT EXISTS idx_hireu_candidate_resumes_job_intentions_gin
    ON hireu_candidate_resumes USING GIN (job_intentions);

-- 简历列表与最新简历查询。
CREATE INDEX IF NOT EXISTS idx_resumes_account_uploaded
    ON resumes (account_id, uploaded_at DESC, id DESC);

-- 知识库管理页按向量状态筛选并按上传时间排序。
CREATE INDEX IF NOT EXISTS idx_knowledge_bases_vector_status_uploaded
    ON knowledge_bases (vector_status, uploaded_at DESC, id DESC);

-- 面试日程按状态与时间范围筛选。
CREATE INDEX IF NOT EXISTS idx_interview_schedule_status_time
    ON interview_schedule (status, interview_time);
