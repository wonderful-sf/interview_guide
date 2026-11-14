package com.scnu.interview_guide.modules.resume.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 简历分析结果实体
 */
@Data
@TableName("resume_analyses")
public class ResumeAnalysisEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 关联的简历ID
     */
    @TableField("resume_id")
    private Long resumeId;

    /**
     * 总分 (0-100)
     */
    @TableField("overall_score")
    private Integer overallScore;

    /**
     * 内容完整性评分 (0-15)
     */
    @TableField("content_score")
    private Integer contentScore;

    /**
     * 结构清晰度评分 (0-15)
     */
    @TableField("structure_score")
    private Integer structureScore;

    /**
     * 技能匹配度评分 (0-20)
     */
    @TableField("skill_match_score")
    private Integer skillMatchScore;

    /**
     * 表达专业性评分 (0-10)
     */
    @TableField("expression_score")
    private Integer expressionScore;

    /**
     * 项目经验评分 (0-40)
     */
    @TableField("project_score")
    private Integer projectScore;

    /**
     * 简历摘要
     */
    @TableField("summary")
    private String summary;

    /**
     * 优点列表 (JSON格式)
     */
    @TableField("strengths_json")
    private String strengthsJson;

    /**
     * 改进建议列表 (JSON格式)
     */
    @TableField("suggestions_json")
    private String suggestionsJson;

    /**
     * 分析时间
     */
    @TableField("analyzed_at")
    private LocalDateTime analyzedAt;
}
