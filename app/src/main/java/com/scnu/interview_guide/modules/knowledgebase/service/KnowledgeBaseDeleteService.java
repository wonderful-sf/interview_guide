package com.scnu.interview_guide.modules.knowledgebase.service;

import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.infrastructure.file.FileStorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 沿用原项目删除语义：先提交数据库删除，再清理存储对象。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeBaseDeleteService {
    private final KnowledgeBasePersistenceService persistence;
    private final FileStorageService storage;

    /** 删除文档、正文与向量；存储清理失败记录可补偿键，不回滚已经提交的数据库删除。 */
    public void deleteKnowledgeBase(Long id) {
        String key = persistence.deleteRecord(id);
        try {
            storage.deleteKnowledgeBase(key);
        } catch (RuntimeException error) {
            log.warn("知识库记录已删除，原文件清理失败，需按存储键补偿: id={}, key={}",
                    id, key, ErrorLogSanitizer.forLogging(error));
        }
    }
}
