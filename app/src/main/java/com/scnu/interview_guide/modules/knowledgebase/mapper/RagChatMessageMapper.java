package com.scnu.interview_guide.modules.knowledgebase.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.scnu.interview_guide.modules.knowledgebase.entity.RagChatMessageEntity;
import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface RagChatMessageMapper extends BaseMapper<RagChatMessageEntity> {
    @Select("""
            SELECT m.* FROM rag_chat_messages m
            WHERE m.session_id=#{id} AND m.message_order < #{before} AND m.status='COMPLETED'
            AND EXISTS(SELECT 1 FROM rag_chat_messages a WHERE a.session_id=m.session_id
              AND a.type='ASSISTANT' AND a.status='COMPLETED'
              AND a.message_order=CASE WHEN m.type='USER' THEN m.message_order+1 ELSE m.message_order END)
            ORDER BY m.message_order DESC LIMIT 10
            """)
    List<RagChatMessageEntity> recentHistory(@Param("id") Long id, @Param("before") int before);

    @Update("""
            UPDATE rag_chat_messages SET status='CANCELLED',content='【已中断】上次回答未正常结束，请重新提问',updated_at=CURRENT_TIMESTAMP
            WHERE session_id=#{id} AND status='PROCESSING' AND created_at < CURRENT_TIMESTAMP - INTERVAL '10 minutes'
            """)
    int recoverStale(@Param("id") Long id);
}
