package com.scnu.interview_guide.modules.resume.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.file.FileStorageService;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 简历删除服务
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResumeDeleteService {

    private final ResumePersistenceService persistenceService;
    private final FileStorageService storageService;

    /**
     * 删除简历
     *
     * @param id 简历ID
     */
    public void deleteResume(Long id) {
        log.info("收到删除简历请求: id={}", id);

        // 获取简历信息(用于删除存储文件)
        ResumeEntity resume = persistenceService.findById(id)
            .orElseThrow(() -> new BusinessException(ErrorCode.RESUME_NOT_FOUND, "简历不存在"));

        // 1. 删除 MinIO 文件
        try {
            storageService.deleteResume(resume.getStorageKey());
        } catch (Exception e) {
            log.warn("删除存储文件失败,继续删除数据库记录: {}", e.getMessage());
        }

        // 2. 删除数据库记录(包括简历分析记录,如果有的话)
        persistenceService.deleteResume(id);

        log.info("简历删除完成: id={}", id);
    }
}
