package com.scnu.interview_guide.modules.resume.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.infrastructure.file.FileHashService;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import com.scnu.interview_guide.modules.resume.mapper.ResumeMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 简历持久化服务
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class ResumePersistenceService {

    private final ResumeMapper resumeMapper;
    private final FileHashService fileHashService;

    /**
     * 保存简历文件元数据与已提取的正文，初始化首次访问记录
     *
     * @param file 上传的简历文件
     * @param resumeText 解析后的简历正文
     * @param storageKey 文件存储标识
     * @param storageUrl 文件访问地址
     * @return 保存成功并回填主键的简历实体
     */
    @Transactional
    public ResumeEntity saveResume(MultipartFile file, String resumeText,
                                   String storageKey, String storageUrl) {
        ResumeEntity resume = new ResumeEntity();
        resume.setFileHash(fileHashService.calculateHash(file));
        resume.setOriginalFilename(file.getOriginalFilename());
        resume.setFileSize(file.getSize());
        resume.setContentType(file.getContentType());
        resume.setStorageKey(storageKey);
        resume.setStorageUrl(storageUrl);
        resume.setResumeText(resumeText);

        LocalDateTime now = LocalDateTime.now();
        resume.setUploadedAt(now);
        resume.setLastAccessedAt(now);
        resume.setAccessCount(1);

        try {
            if (resumeMapper.insert(resume) != 1) {
                throw new BusinessException(ErrorCode.RESUME_UPLOAD_FAILED, "保存简历失败");
            }
        } catch (DataAccessException e) {
            log.error("保存简历失败: {}", ErrorLogSanitizer.summarize(e), ErrorLogSanitizer.forLogging(e));
            throw new BusinessException(ErrorCode.RESUME_UPLOAD_FAILED, "保存简历失败");
        }
        return resume;
    }

    /**
     * 根据文件内容哈希查找已有简历，命中后增加访问次数并更新访问时间
     *
     * @param file 上传的文件
     * @return 已有简历及更新后的访问记录，未找到时返回空
     */
    @Transactional
    public Optional<ResumeEntity> findExistingResume(MultipartFile file) {
        String fileHash = fileHashService.calculateHash(file);
        ResumeEntity existing = resumeMapper.selectOne(new LambdaQueryWrapper<ResumeEntity>()
                .eq(ResumeEntity::getFileHash, fileHash));
        if (existing == null) {
            return Optional.empty();
        }

        LambdaUpdateWrapper<ResumeEntity> update = new LambdaUpdateWrapper<>();
        update.eq(ResumeEntity::getId, existing.getId())
                .setIncrBy(ResumeEntity::getAccessCount, 1)
                .set(ResumeEntity::getLastAccessedAt, LocalDateTime.now());
        if (resumeMapper.update(null, update) != 1) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "更新简历访问记录失败");
        }

        return Optional.of(resumeMapper.selectById(existing.getId()));
    }
}
