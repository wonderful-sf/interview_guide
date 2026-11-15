package com.scnu.interview_guide.modules.knowledgebase.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseQuestionEntity;
import com.scnu.interview_guide.modules.knowledgebase.dto.QuestionBankDTO.CategoryCount;
import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface KnowledgeBaseQuestionMapper extends BaseMapper<KnowledgeBaseQuestionEntity> {
    @Select("SELECT category,count(*) AS count FROM knowledge_base_questions WHERE knowledge_base_id=#{id} GROUP BY category ORDER BY count(*) DESC,category")
    List<CategoryCount> categories(@Param("id") Long id);
}
