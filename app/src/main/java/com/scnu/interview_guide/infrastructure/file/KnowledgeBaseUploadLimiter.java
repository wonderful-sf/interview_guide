package com.scnu.interview_guide.infrastructure.file;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

/** 与原项目一致：限制单实例上传并发，繁忙时直接拒绝，不占用线程排队。 */
@Component
public class KnowledgeBaseUploadLimiter {
    private final Semaphore permits;

    public KnowledgeBaseUploadLimiter(@Value("${app.knowledge-base.upload.max-concurrent:2}") int maxConcurrent) {
        if (maxConcurrent < 1) throw new IllegalArgumentException("知识库上传并发上限必须大于 0");
        permits = new Semaphore(maxConcurrent);
    }

    /** 限制同时进行的校验、解析、存储操作，异常时也释放许可。 */
    public <T> T execute(Supplier<T> action) {
        if (!permits.tryAcquire()) throw new BusinessException(ErrorCode.BAD_REQUEST, "知识库上传繁忙，请稍后重试");
        try {
            return action.get();
        } finally {
            permits.release();
        }
    }
}
