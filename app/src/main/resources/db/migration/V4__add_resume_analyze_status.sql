-- 添加简历分析状态字段
-- 异步任务状态：PENDING(待处理)、PROCESSING(处理中)、SUCCESS(成功)、FAILED(失败)

ALTER TABLE resumes
ADD COLUMN analyze_status VARCHAR(20) DEFAULT 'PENDING',
ADD COLUMN analyze_error TEXT;

-- 为现有记录设置状态
-- 有分析结果且分数 > 0 的设为 SUCCESS
UPDATE resumes r
SET analyze_status = 'SUCCESS'
WHERE EXISTS (
    SELECT 1 FROM resume_analyses ra
    WHERE ra.resume_id = r.id AND ra.overall_score > 0
);

-- 有分析结果但分数 = 0 的设为 FAILED
UPDATE resumes r
SET analyze_status = 'FAILED',
    analyze_error = (
        SELECT ra.summary
        FROM resume_analyses ra
        WHERE ra.resume_id = r.id
        ORDER BY ra.analyzed_at DESC
        LIMIT 1
    )
WHERE EXISTS (
    SELECT 1 FROM resume_analyses ra
    WHERE ra.resume_id = r.id AND ra.overall_score = 0
);

-- 创建索引加速状态查询
CREATE INDEX idx_resumes_analyze_status ON resumes(analyze_status);
