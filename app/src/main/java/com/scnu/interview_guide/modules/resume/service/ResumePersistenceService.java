package com.scnu.interview_guide.modules.resume.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.file.FileHashService;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import com.scnu.interview_guide.modules.resume.mapper.ResumeMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 简历持久化服务
 */
@Service
@RequiredArgsConstructor
public class ResumePersistenceService {

    private final ResumeMapper resumeMapper;
    private final FileHashService fileHashService;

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
