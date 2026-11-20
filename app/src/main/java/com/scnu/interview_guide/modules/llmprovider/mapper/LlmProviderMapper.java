package com.scnu.interview_guide.modules.llmprovider.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.scnu.interview_guide.modules.llmprovider.entity.LlmProviderEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface LlmProviderMapper extends BaseMapper<LlmProviderEntity> {
    @Select("""
            SELECT p.* FROM llm_providers p
            JOIN llm_global_settings s ON s.default_chat_provider_id = p.id
            WHERE s.id = 1
            """)
    LlmProviderEntity findDefaultChat();
}
