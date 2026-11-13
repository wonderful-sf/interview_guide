package com.scnu.interview_guide.modules.resume.service;

import com.scnu.interview_guide.common.config.AppConfigProperties;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.infrastructure.file.FileStorageService;
import com.scnu.interview_guide.infrastructure.file.FileValidationService;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;
import java.util.Optional;

/**
 * 简历上传服务，组织文件校验、去重、解析、存储和元数据保存
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResumeUploadService {

    private final ResumeParseService parseService;
    private final FileStorageService storageService;
    private final ResumePersistenceService persistenceService;
    private final AppConfigProperties appConfig;
    private final FileValidationService fileValidationService;

    private static final long MAX_FILE_SIZE = 10 * 1024 * 1024;

    /**
     * 上传并保存简历，重复文件复用已有记录，保存失败时补偿删除新文件
     */
    public Map<String, Object> uploadResume(MultipartFile file) {
        fileValidationService.validateFile(file, MAX_FILE_SIZE, "简历");
        validateContentType(parseService.detectContentType(file));

        Optional<ResumeEntity> existing = persistenceService.findExistingResume(file);
        if (existing.isPresent()) {
            return toUploadResult(existing.get(), true);
        }

        String resumeText = parseService.parseResume(file);
        if (resumeText == null || resumeText.isBlank()) {
            throw new BusinessException(ErrorCode.RESUME_PARSE_FAILED,
                    "无法从文件中提取文本内容，请确保文件不是扫描版PDF");
        }

        String fileKey = storageService.uploadResume(file);
        ResumeEntity savedResume;
        try {
            String fileUrl = storageService.getFileUrl(fileKey);
            savedResume = persistenceService.saveResume(file, resumeText, fileKey, fileUrl);
        } catch (RuntimeException saveError) {
            try {
                storageService.deleteResume(fileKey);
            } catch (RuntimeException cleanupError) {
                saveError.addSuppressed(cleanupError);
                log.error("保存简历失败后的文件清理失败，需检查对象: fileKey={}", fileKey,
                        ErrorLogSanitizer.forLogging(cleanupError));
            }
            throw saveError;
        }
        return toUploadResult(savedResume, false);
    }

    /**
     * 沿用原项目的简历和存储返回层级，分析任务接入前不声明分析状态
     */
    private Map<String, Object> toUploadResult(ResumeEntity resume, boolean duplicate) {
        return Map.of(
                "resume", Map.of(
                        "id", resume.getId(),
                        "filename", resume.getOriginalFilename()
                ),
                "storage", Map.of(
                        "fileKey", resume.getStorageKey() != null ? resume.getStorageKey() : "",
                        "fileUrl", resume.getStorageUrl() != null ? resume.getStorageUrl() : "",
                        "resumeId", resume.getId()
                ),
                "enqueueAccepted", false,
                "message", duplicate
                        ? "检测到重复文件，已返回现有简历；AI 分析尚未接入"
                        : "简历已保存，AI 分析尚未接入",
                "duplicate", duplicate
        );
    }

    /**
     * 验证文件类型
     */
    private void validateContentType(String contentType) {
        fileValidationService.validateContentTypeByList(
                contentType,
                appConfig.getAllowedTypes(),
                "不支持的文件类型: " + contentType
        );
    }
}
