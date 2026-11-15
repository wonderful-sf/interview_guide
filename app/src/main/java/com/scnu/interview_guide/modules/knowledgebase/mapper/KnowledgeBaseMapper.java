package com.scnu.interview_guide.modules.knowledgebase.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface KnowledgeBaseMapper extends BaseMapper<KnowledgeBaseEntity> {
    @Update("UPDATE knowledge_bases SET access_count=access_count+1, last_accessed_at=CURRENT_TIMESTAMP WHERE id=#{id}")
    int incrementAccess(@Param("id") Long id);

    @Select("SELECT DISTINCT category FROM knowledge_bases WHERE category IS NOT NULL ORDER BY category")
    List<String> findCategories();

    @Select("SELECT COALESCE(SUM(access_count),0) FROM knowledge_bases")
    long sumAccessCount();

    @Select("SELECT COALESCE(SUM(question_count),0) FROM knowledge_bases")
    long sumQuestionCount();

    @Select("SELECT * FROM knowledge_bases WHERE id=#{id} FOR UPDATE")
    KnowledgeBaseEntity findForUpdate(@Param("id") Long id);
}
