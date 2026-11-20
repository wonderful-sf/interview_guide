package com.scnu.interview_guide.modules.hireucommunication.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.scnu.interview_guide.modules.hireucommunication.entity.HireUMessageEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface HireUMessageMapper extends BaseMapper<HireUMessageEntity> {
    @Select("""
            <script>
            SELECT recent.*
            FROM hireu_conversations AS conversation
            CROSS JOIN LATERAL (
                SELECT message.*
                FROM hireu_messages AS message
                WHERE message.conversation_id = conversation.id
                <if test="spokenOnly">AND message.message_type IN ('TEXT', 'GREETING')</if>
                ORDER BY message.id DESC LIMIT 1
            ) AS recent
            WHERE conversation.id IN
            <foreach collection="conversationIds" item="id" open="(" separator="," close=")">
                #{id}
            </foreach>
            </script>
            """)
    List<HireUMessageEntity> selectLatestByConversationIds(@Param("conversationIds") List<Long> conversationIds,
                                                          @Param("spokenOnly") boolean spokenOnly);
}
