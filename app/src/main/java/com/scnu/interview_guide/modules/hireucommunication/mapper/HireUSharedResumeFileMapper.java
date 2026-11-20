package com.scnu.interview_guide.modules.hireucommunication.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.scnu.interview_guide.modules.hireucommunication.entity.HireUSharedResumeFileEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface HireUSharedResumeFileMapper extends BaseMapper<HireUSharedResumeFileEntity> {
    @Select("SELECT filename FROM hireu_shared_resume_files WHERE conversation_id = #{conversationId}")
    String findFilename(Long conversationId);
}
