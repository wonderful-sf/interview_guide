package com.scnu.interview_guide.modules.hireuresume.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.scnu.interview_guide.modules.hireuresume.entity.OnlineResumeEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface OnlineResumeMapper extends BaseMapper<OnlineResumeEntity> {

    /**
     * 在 SQL 内完成公开性、账号状态、已沟通过滤与标签粗排，再按命中标签数截断。
     * 标签按大小写不敏感比较，关键词覆盖求职意向、技能标签与工作、项目经历。
     * requireTags 为真时要求至少命中一个标签，用于 HR 显式指定的技能条件。
     */
    @Select("""
            <script>
            SELECT r.*
            FROM hireu_candidate_resumes AS r
            JOIN hireu_accounts AS a ON a.id = r.candidate_account_id
            WHERE r.is_public = TRUE
              AND r.job_intentions &lt;&gt; '[]'::jsonb
              AND a.enabled = TRUE
              AND a.role = 'CANDIDATE'
            <if test="keyword != null">
              AND (r.full_name ILIKE #{keyword} OR r.job_intentions::text ILIKE #{keyword}
                   OR r.skill_tags::text ILIKE #{keyword}
                   OR r.work_experiences::text ILIKE #{keyword} OR r.project_experiences::text ILIKE #{keyword})
            </if>
            <if test="requireTags and tags != null and tags.size() &gt; 0">
              AND EXISTS (
                  SELECT 1
                  FROM unnest(ARRAY[<foreach collection="tags" item="tag" separator=",">LOWER(#{tag})</foreach>])
                       AS wanted(tag)
                  WHERE wanted.tag IN (SELECT LOWER(value) FROM jsonb_array_elements_text(r.skill_tags))
                     OR wanted.tag IN (SELECT LOWER(value) FROM jsonb_array_elements_text(r.job_intentions))
                     OR r.work_experiences::text ILIKE '%' || wanted.tag || '%'
                     OR r.project_experiences::text ILIKE '%' || wanted.tag || '%'
              )
            </if>
            <if test="excludeCommunicated">
              AND NOT EXISTS (
                  SELECT 1 FROM hireu_conversations AS c
                  WHERE c.hr_account_id = #{hrAccountId}
                    AND c.candidate_account_id = r.candidate_account_id
                    <if test="jobId != null">AND c.job_id = #{jobId}</if>
              )
            </if>
            ORDER BY
            <if test="tags != null and tags.size() &gt; 0">
              (SELECT COUNT(DISTINCT LOWER(tag.value))
               FROM (SELECT jsonb_array_elements_text(r.skill_tags) AS value
                     UNION ALL
                     SELECT jsonb_array_elements_text(r.job_intentions)) AS tag
               WHERE LOWER(tag.value) IN
               <foreach collection="tags" item="tag" open="(" separator="," close=")">LOWER(#{tag})</foreach>
              ) DESC,
            </if>
            r.updated_at DESC
            LIMIT #{limit}
            </script>
            """)
    List<OnlineResumeEntity> searchPublicForHrAssistant(@Param("hrAccountId") Long hrAccountId,
                                                       @Param("jobId") Long jobId,
                                                       @Param("keyword") String keyword,
                                                       @Param("tags") List<String> tags,
                                                       @Param("requireTags") boolean requireTags,
                                                       @Param("excludeCommunicated") boolean excludeCommunicated,
                                                       @Param("limit") int limit);
}
