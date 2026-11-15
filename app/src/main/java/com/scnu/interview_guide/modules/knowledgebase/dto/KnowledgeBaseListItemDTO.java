package com.scnu.interview_guide.modules.knowledgebase.dto;

import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import java.time.LocalDateTime;

/** 列表与详情元数据，不在列表响应中携带大段正文和存储凭据。 */
public record KnowledgeBaseListItemDTO(
        Long id, String name, String category, String originalFilename, Long fileSize, String contentType,
        LocalDateTime uploadedAt, LocalDateTime lastAccessedAt, Integer accessCount, Integer questionCount,
        String vectorStatus, String vectorError, Integer chunkCount, Integer textLength,
        String questionGenStatus, String questionGenError) {
    public static KnowledgeBaseListItemDTO from(KnowledgeBaseEntity entity) {
        return new KnowledgeBaseListItemDTO(entity.getId(), entity.getName(), entity.getCategory(),
                entity.getOriginalFilename(), entity.getFileSize(), entity.getContentType(), entity.getUploadedAt(),
                entity.getLastAccessedAt(), entity.getAccessCount(), entity.getQuestionCount(), entity.getVectorStatus(),
                entity.getVectorError(), entity.getChunkCount(), entity.getTextLength(),
                entity.getQuestionGenStatus()==null ? "NONE" : entity.getQuestionGenStatus(), entity.getQuestionGenError());
    }
}
