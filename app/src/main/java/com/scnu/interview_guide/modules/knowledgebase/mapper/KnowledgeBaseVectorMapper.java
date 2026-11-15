package com.scnu.interview_guide.modules.knowledgebase.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** 向量生成与写入由 Spring AI 完成，此处仅处理批次替换与清理。 */
@Mapper
public interface KnowledgeBaseVectorMapper {

    @Delete("DELETE FROM vector_store WHERE metadata->>'kb_id' = #{id}")
    int deleteActive(@Param("id") String id);

    @Delete("DELETE FROM vector_store WHERE metadata->>'kb_vector_job_id' = #{jobId}")
    int deleteJob(@Param("jobId") String jobId);

    @Delete("DELETE FROM vector_store WHERE metadata->>'source_kb_id' = #{id}")
    int deleteBySource(@Param("id") String id);

    @Update("""
            UPDATE vector_store
            SET metadata = jsonb_set(metadata, '{kb_id}', to_jsonb(CAST(#{id} AS text)), true)
                           - 'kb_vector_job_id' - 'kb_target_id' - 'kb_vector_attempt_id'
            WHERE metadata->>'kb_vector_job_id' = #{jobId}
              AND metadata->>'source_kb_id' = #{id}
            """)
    int activateJob(@Param("id") String id, @Param("jobId") String jobId);

    /** 清理已失去执行权的临时数据；正式向量和当前有效代次不受影响。 */
    @Delete("""
            DELETE FROM vector_store v
            WHERE v.metadata->>'kb_vector_job_id' IS NOT NULL
              AND NOT EXISTS (
                SELECT 1 FROM knowledge_bases k
                WHERE k.id::text = v.metadata->>'source_kb_id'
                  AND k.vector_attempt_id = v.metadata->>'kb_vector_attempt_id'
                  AND k.vector_status IN ('PENDING', 'PROCESSING')
              )
            """)
    int deleteAbandoned();
}
