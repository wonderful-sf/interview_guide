package com.scnu.interview_guide.modules.knowledgebase.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.infrastructure.file.*;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/** 上传编排：校验→去重→解析→存储→保存→后台向量化。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeBaseUploadService {
    private static final long MAX_FILE_SIZE = 50L * 1024 * 1024;
    private final FileValidationService validation;
    private final FileHashService hashService;
    private final KnowledgeBaseParseService parseService;
    private final FileStorageService storage;
    private final KnowledgeBasePersistenceService persistence;
    private final KnowledgeBaseUploadLimiter limiter;
    private final KnowledgeBaseVectorEnqueueService enqueue;

    /** 上传文档并保存正文，返回与原项目一致的 knowledgeBase/storage 嵌套结果。 */
    public Map<String, Object> uploadKnowledgeBase(MultipartFile file, String name, String category) {
        return limiter.execute(() -> doUpload(file, name, category));
    }

    /** 执行一次上传；解析和 S3 请求均在数据库事务之外。 */
    private Map<String, Object> doUpload(MultipartFile file, String name, String category) {
        validation.validateFile(file, MAX_FILE_SIZE, "知识库");
        String filename = filename(file.getOriginalFilename());
        String normalizedName = normalize(name, 255, "名称");
        String normalizedCategory = normalize(category, 100, "分类");
        String contentType = parseService.detectAndValidateContentType(file);
        String hash = hashService.calculateHash(file);
        var existing = persistence.findByHash(hash);
        if (existing.isPresent()) return result(persistence.handleDuplicate(existing.get().getId()), true);

        String text = parseService.parseContent(file);
        String key = storage.uploadKnowledgeBase(file);
        KnowledgeBaseEntity entity = new KnowledgeBaseEntity();
        try {
            entity.setFileHash(hash);
            entity.setName(normalizedName != null ? normalizedName : defaultName(filename));
            entity.setCategory(normalizedCategory);
            entity.setOriginalFilename(filename);
            entity.setFileSize(file.getSize());
            entity.setContentType(contentType);
            entity.setStorageKey(key);
            entity.setStorageUrl(storage.getFileUrl(key));
            entity.setDocumentText(text);
            entity.setTextLength(text.length());
            persistence.save(entity);
        } catch (RuntimeException saveError) {
            compensate(key, saveError);
            // 唯一索引是并发去重的最后保障；失败事务已由独立 Service 回滚。
            if (saveError instanceof DuplicateKeyException) {
                var winner = persistence.findByHash(hash);
                if (winner.isPresent()) return result(persistence.handleDuplicate(winner.get().getId()), true);
            }
            throw saveError;
        }
        // 文件和正文已提交，投递失败不能进入上面的原件删除补偿。
        boolean accepted = enqueue.enqueueUpload(entity.getId());
        persistence.refreshVectorStatus(entity);
        return result(entity, false, accepted);
    }

    /** 数据库保存失败后只清理本次新上传对象，清理失败不覆盖原始异常。 */
    private void compensate(String key, RuntimeException original) {
        try {
            storage.deleteKnowledgeBase(key);
        } catch (RuntimeException cleanupError) {
            original.addSuppressed(cleanupError);
            log.error("知识库上传补偿失败，需按存储键清理: key={}", key, ErrorLogSanitizer.forLogging(cleanupError));
        }
    }

    /** 重复文件不重投，返回已有状态。 */
    private Map<String, Object> result(KnowledgeBaseEntity entity, boolean duplicate) {
        return result(entity, duplicate, false);
    }

    /** 返回真实状态与投递结果，前端可继续轮询后台任务。 */
    private Map<String, Object> result(KnowledgeBaseEntity entity, boolean duplicate, boolean accepted) {
        return Map.of("knowledgeBase", Map.of("id", entity.getId(), "name", entity.getName(),
                        "category", entity.getCategory() == null ? "" : entity.getCategory(),
                        "fileSize", entity.getFileSize(), "vectorStatus", entity.getVectorStatus(),
                        "textLength", entity.getTextLength()),
                "storage", Map.of("fileKey", entity.getStorageKey(), "fileUrl", entity.getStorageUrl()),
                "duplicate", duplicate, "enqueueAccepted", accepted,
                "message", duplicate ? "检测到重复文件，已返回现有文档和处理状态"
                        : "NOT_INDEXED".equals(entity.getVectorStatus()) ? "文档已保存；未开启后台向量化"
                        : "FAILED".equals(entity.getVectorStatus()) ? "文档已保存；向量化失败，请重新向量化"
                        : "文档已保存，已提交后台向量化");
    }

    /** 规范化名称和分类并在上传前校验数据库长度。 */
    static String normalize(String value, int maxLength, String label) {
        if (value == null || value.isBlank()) return null;
        String normalized = value.trim();
        if (normalized.length() > maxLength) throw new BusinessException(ErrorCode.BAD_REQUEST, label + "过长");
        return normalized;
    }

    /** 去除客户端可能附带的目录，只保留文件名。 */
    private String filename(String original) {
        if (original == null || original.isBlank()) return "未命名文档.txt";
        String normalized = original.replace('\\', '/');
        normalized = normalized.substring(normalized.lastIndexOf('/') + 1);
        if (normalized.isBlank() || normalized.length() > 255 || normalized.chars().anyMatch(Character::isISOControl)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "文件名无效或过长");
        }
        return normalized;
    }

    /** 默认名称使用去掉扩展名的文件名。 */
    private String defaultName(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot > 0 ? filename.substring(0, dot) : filename;
    }
}
