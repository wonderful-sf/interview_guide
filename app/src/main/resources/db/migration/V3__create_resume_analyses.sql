-- 创建简历分析结果表
CREATE TABLE resume_analyses (
    id BIGSERIAL PRIMARY KEY,
    resume_id BIGINT NOT NULL,
    overall_score INTEGER,
    content_score INTEGER,
    structure_score INTEGER,
    skill_match_score INTEGER,
    expression_score INTEGER,
    project_score INTEGER,
    summary TEXT,
    strengths_json TEXT,
    suggestions_json TEXT,
    analyzed_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (resume_id) REFERENCES resumes(id) ON DELETE CASCADE
);

-- 创建索引
CREATE INDEX idx_resume_analyses_resume_id ON resume_analyses(resume_id);
CREATE INDEX idx_resume_analyses_analyzed_at ON resume_analyses(analyzed_at);
