package com.scnu.interview_guide.modules.knowledgebase.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.scnu.interview_guide.modules.knowledgebase.entity.RagChatSessionEntity;
import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface RagChatSessionMapper extends BaseMapper<RagChatSessionEntity> {
    @Select("SELECT * FROM rag_chat_sessions WHERE id=#{id} FOR UPDATE")
    RagChatSessionEntity findForUpdate(@Param("id") Long id);

    @Select("SELECT * FROM rag_chat_sessions WHERE id=#{id} AND account_id=#{accountId} FOR UPDATE")
    RagChatSessionEntity findOwnedForUpdate(@Param("id") Long id, @Param("accountId") Long accountId);

    @Select("SELECT knowledge_base_id FROM rag_session_knowledge_bases WHERE session_id=#{id} ORDER BY selection_order")
    List<Long> knowledgeBaseIds(@Param("id") Long id);

    @Insert("INSERT INTO rag_session_knowledge_bases(session_id,knowledge_base_id,selection_order) VALUES(#{sessionId},#{kbId},#{position})")
    int addKnowledgeBase(@Param("sessionId") Long sessionId, @Param("kbId") Long kbId, @Param("position") int position);

    @Delete("DELETE FROM rag_session_knowledge_bases WHERE session_id=#{id}")
    int clearKnowledgeBases(@Param("id") Long id);
}
