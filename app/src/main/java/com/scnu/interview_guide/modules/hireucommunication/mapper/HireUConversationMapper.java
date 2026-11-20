package com.scnu.interview_guide.modules.hireucommunication.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.scnu.interview_guide.modules.hireucommunication.entity.HireUConversationEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

@Mapper
public interface HireUConversationMapper extends BaseMapper<HireUConversationEntity> {
    @Insert("""
            INSERT INTO hireu_conversations
                (candidate_account_id, hr_account_id, job_id, status, contact_status, resume_status, created_at, updated_at)
            VALUES
                (#{candidateId}, #{hrId}, #{jobId}, 'ACTIVE', 'LOCKED', 'LOCKED', #{now}, #{now})
            ON CONFLICT (candidate_account_id, job_id) DO NOTHING
            """)
    int insertIfAbsent(@Param("candidateId") Long candidateId,
                       @Param("hrId") Long hrId,
                       @Param("jobId") Long jobId,
                       @Param("now") LocalDateTime now);
}
