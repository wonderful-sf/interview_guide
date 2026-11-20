package com.scnu.interview_guide.modules.hireujob.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.scnu.interview_guide.modules.hireujob.entity.HireUJobEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface HireUJobMapper extends BaseMapper<HireUJobEntity> {
    @Select("""
            SELECT DISTINCT tag.value AS skill_tag
            FROM hireu_jobs AS job
            CROSS JOIN LATERAL jsonb_array_elements_text(job.skill_tags) AS tag(value)
            WHERE job.status = 'PUBLISHED' AND job.deleted_at IS NULL
            ORDER BY tag.value
            """)
    List<String> findPublishedSkillTags();
}
