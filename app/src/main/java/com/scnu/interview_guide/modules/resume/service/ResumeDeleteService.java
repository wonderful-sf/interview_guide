package com.scnu.interview_guide.modules.resume.service;

import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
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
    public void deleteResume(Long accountId, Long id) {
        log.info("收到删除简历请求: id={}", id);

        ResumeEntity resume = persistenceService.deleteResume(accountId, id);

        try {
            storageService.deleteResume(resume.getStorageKey());
        } catch (RuntimeException e) {
            log.warn("简历的存储文件清理失败: id={}, fileKey={}", id, resume.getStorageKey(),
                    ErrorLogSanitizer.forLogging(e));
        }

        log.info("简历删除完成: id={}", id);
    }
}
