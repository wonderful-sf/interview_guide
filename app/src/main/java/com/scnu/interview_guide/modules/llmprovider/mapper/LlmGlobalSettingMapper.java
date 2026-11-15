package com.scnu.interview_guide.modules.llmprovider.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.scnu.interview_guide.modules.llmprovider.entity.LlmGlobalSettingEntity;
import org.apache.ibatis.annotations.*;

@Mapper
public interface LlmGlobalSettingMapper extends BaseMapper<LlmGlobalSettingEntity> {
    @Select("SELECT * FROM llm_global_settings WHERE id=1 FOR UPDATE")
    LlmGlobalSettingEntity lockSettings();
}
