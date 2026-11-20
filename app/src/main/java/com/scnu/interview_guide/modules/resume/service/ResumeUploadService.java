package com.scnu.interview_guide.modules.resume.service;

import com.scnu.interview_guide.common.config.AppConfigProperties;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.common.model.AsyncTaskStatus;
import com.scnu.interview_guide.infrastructure.file.FileStorageService;
import com.scnu.interview_guide.infrastructure.file.FileValidationService;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import com.scnu.interview_guide.modules.resume.listener.AnalyzeStreamProducer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;
import java.util.Optional;

/**
 * 简历上传服务，组织文件校验、去重、解析、存储和元数据保存
 * AI 分析改为异步处理，通过 Redis Stream 实现
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResumeUploadService {

    private final ResumeParseService parseService;
    private final FileStorageService storageService;
    private final ResumePersistenceService persistenceService;
    private final AnalyzeStreamProducer analyzeStreamProducer;
    private final AppConfigProperties appConfig;
    private final FileValidationService fileValidationService;

    private static final long MAX_FILE_SIZE = 10 * 1024 * 1024;

    /**
     * 上传并分析简历（异步）
     *
     * @param file 简历文件
     * @return 上传结果（分析将异步进行）
     */
    public Map<String, Object> uploadResume(Long accountId, MultipartFile file) {
        fileValidationService.validateFile(file, MAX_FILE_SIZE, "简历");
        validateContentType(parseService.detectContentType(file));

        // 检查重复
        Optional<ResumeEntity> existing = persistenceService.findExistingResume(accountId, file);
        if (existing.isPresent()) {
            return toUploadResult(existing.get(), true,
                    existing.get().getAnalyzeStatusEnum() != AsyncTaskStatus.FAILED);
        }

        // 解析简历文本
        String resumeText = parseService.parseResume(file);
        if (resumeText == null || resumeText.isBlank()) {
            throw new BusinessException(ErrorCode.RESUME_PARSE_FAILED,
                    "无法从文件中提取文本内容，请确保文件不是扫描版PDF");
        }

        // 存储文件
        String fileKey = storageService.uploadResume(file);
        ResumeEntity savedResume;

        try {
            String fileUrl = storageService.getFileUrl(fileKey);
            // 保存到数据库，状态为 PENDING
            savedResume = persistenceService.saveResume(accountId, file, resumeText, fileKey, fileUrl);

        } catch (RuntimeException saveError) {
            // 保存失败，删除已上传的文件
            try {
                storageService.deleteResume(fileKey);
            } catch (RuntimeException cleanupError) {
                saveError.addSuppressed(cleanupError);
                log.error("保存简历失败后的文件清理失败，需检查对象: fileKey={}", fileKey,
                        ErrorLogSanitizer.forLogging(cleanupError));
            }
            if (saveError instanceof DuplicateKeyException) {
                Optional<ResumeEntity> concurrentUpload = persistenceService.findExistingResume(accountId, file);
                if (concurrentUpload.isPresent()) {
                    ResumeEntity resume = concurrentUpload.get();
                    return toUploadResult(resume, true, resume.getAnalyzeStatusEnum() != AsyncTaskStatus.FAILED);
                }
                throw new BusinessException(ErrorCode.RESUME_UPLOAD_FAILED, "保存简历失败，请重试");
            }
            throw saveError;
        }

        // 发送分析任务到 Redis Stream
        boolean enqueueAccepted = analyzeStreamProducer.sendAnalyzeTask(savedResume.getId());

        savedResume.setAnalyzeStatusEnum(enqueueAccepted ? AsyncTaskStatus.PENDING : AsyncTaskStatus.FAILED);
        return toUploadResult(savedResume, false, enqueueAccepted);
    }

    /**
     * 构建上传结果响应
     */
    private Map<String, Object> toUploadResult(ResumeEntity resume, boolean duplicate, boolean enqueueAccepted) {
        String message;
        String analyzeStatus;

        if (duplicate) {
            message = "检测到重复文件，已返回现有简历";
            // 重复文件返回其当前状态
            analyzeStatus = resume.getAnalyzeStatusEnum().name();
        } else {
            message = enqueueAccepted ? "简历已保存，AI 分析将在后台进行"
                    : "简历已保存，但分析任务投递失败，请稍后重新分析";
            analyzeStatus = resume.getAnalyzeStatusEnum().name();
        }

        return Map.of(
                "resume", Map.of(
                        "id", resume.getId(),
                        "filename", resume.getOriginalFilename(),
                        "analyzeStatus", analyzeStatus
                ),
                "storage", Map.of(
                        "fileKey", resume.getStorageKey() != null ? resume.getStorageKey() : "",
                        "fileUrl", resume.getStorageUrl() != null ? resume.getStorageUrl() : "",
                        "resumeId", resume.getId()
                ),
                "enqueueAccepted", enqueueAccepted,
                "message", message,
                "duplicate", duplicate
        );
    }

    /** 重置终态任务后在事务外重新投递，投递失败向调用方返回明确错误。 */
    public void reanalyze(Long accountId, Long id) {
        if (!persistenceService.prepareReanalysis(accountId, id)) return;
        if (!analyzeStreamProducer.sendAnalyzeTask(id)) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "分析任务投递失败，请稍后重试");
        }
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
