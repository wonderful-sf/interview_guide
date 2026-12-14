package com.scnu.interview_guide.modules.resume.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.model.AsyncTaskStatus;
import com.scnu.interview_guide.infrastructure.file.FileHashService;
import com.scnu.interview_guide.modules.resume.entity.ResumeAnalysisEntity;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import com.scnu.interview_guide.modules.resume.mapper.ResumeAnalysisMapper;
import com.scnu.interview_guide.modules.resume.mapper.ResumeMapper;
import com.scnu.interview_guide.modules.resume.dto.ResumeAnalysisResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 简历持久化服务
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class ResumePersistenceService {

    private final ResumeMapper resumeMapper;
    private final ResumeAnalysisMapper analysisMapper;
    private final FileHashService fileHashService;
    private final ObjectMapper objectMapper;

    /**
     * 保存简历文件元数据与已提取的正文，初始化首次访问记录
     *
     * @param file 上传的简历文件
     * @param resumeText 解析后的简历正文
     * @param storageKey 文件存储标识
     * @return 保存成功并回填主键的简历实体
     */
    @Transactional
    public ResumeEntity saveResume(Long accountId, MultipartFile file, String resumeText,
                                   String storageKey) {
        ResumeEntity resume = new ResumeEntity();
        resume.setAccountId(accountId);
        resume.setFileHash(fileHashService.calculateHash(file));
        resume.setOriginalFilename(file.getOriginalFilename());
        resume.setFileSize(file.getSize());
        resume.setContentType(file.getContentType());
        resume.setStorageKey(storageKey);
        resume.setResumeText(resumeText);

        LocalDateTime now = LocalDateTime.now();
        resume.setUploadedAt(now);
        resume.setLastAccessedAt(now);
        resume.setAccessCount(1);

        // 初始化分析状态为 PENDING
        resume.setAnalyzeStatusEnum(AsyncTaskStatus.PENDING);
        resume.setAnalyzeUpdatedAt(now);
        resume.setAnalyzeRecoveryCount(0);

        try {
            if (resumeMapper.insert(resume) != 1) {
                throw new BusinessException(ErrorCode.RESUME_UPLOAD_FAILED, "保存简历失败");
            }
        } catch (DuplicateKeyException e) {
            throw e;
        } catch (DataAccessException e) {
            log.error("保存简历失败", e);
            throw new BusinessException(ErrorCode.RESUME_UPLOAD_FAILED, "保存简历失败");
        }
        return resume;
    }

    /**
     * 根据文件内容哈希查找已有简历,命中后增加访问次数并更新访问时间
     *
     * @param file 上传的文件
     * @return 已有简历及更新后的访问记录，未找到时返回空
     */
    @Transactional
    public Optional<ResumeEntity> findExistingResume(Long accountId, MultipartFile file) {
        String fileHash = fileHashService.calculateHash(file);
        ResumeEntity existing = resumeMapper.selectOne(forAccount(accountId)
                .eq(ResumeEntity::getFileHash, fileHash)
                .last("FOR UPDATE"));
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

    /**
     * 根据 ID 获取简历
     */
    public Optional<ResumeEntity> findById(Long id) {
        return Optional.ofNullable(resumeMapper.selectById(id));
    }

    /**
     * 根据账号及 ID 获取简历，用于校验用户发起的操作。
     */
    public ResumeEntity requireOwned(Long accountId, Long id) {
        ResumeEntity resume = resumeMapper.selectOne(forAccount(accountId).eq(ResumeEntity::getId, id));
        if (resume == null) throw new BusinessException(ErrorCode.RESUME_NOT_FOUND, "简历不存在");
        return resume;
    }

    /** 获取当前账号的简历管理列表。 */
    public List<ResumeEntity> findAllResumes(Long accountId) {
        return resumeMapper.selectList(forAccount(accountId));
    }

    /** 查询指定账号最近上传的文件简历，仅投影助手摘要所需字段。 */
    public List<ResumeEntity> findRecentFileResumes(Long accountId, int limit) {
        int boundedLimit = Math.clamp(limit, 1, 5);
        return resumeMapper.selectList(forAccount(accountId)
                .select(ResumeEntity::getId, ResumeEntity::getOriginalFilename,
                        ResumeEntity::getAnalyzeStatus, ResumeEntity::getUploadedAt)
                .isNotNull(ResumeEntity::getStorageKey)
                .ne(ResumeEntity::getStorageKey, "")
                .orderByDesc(ResumeEntity::getUploadedAt, ResumeEntity::getId)
                .last("LIMIT " + boundedLimit));
    }

    /** 文件选择仅查询标识与名称。 */
    public List<ResumeEntity> findFiles(Long accountId) {
        return resumeMapper.selectList(filesByAccount(accountId));
    }

    /** 仅读取该账号最近上传的文件简历标识与文件名。 */
    public Optional<ResumeEntity> findLatestFile(Long accountId) {
        return Optional.ofNullable(resumeMapper.selectOne(filesByAccount(accountId).last("LIMIT 1")));
    }

    /** 按上传时间排序，排除没有原始文件的简历记录。 */
    private LambdaQueryWrapper<ResumeEntity> filesByAccount(Long accountId) {
        return forAccount(accountId)
                .select(ResumeEntity::getId, ResumeEntity::getOriginalFilename)
                .isNotNull(ResumeEntity::getStorageKey)
                .ne(ResumeEntity::getStorageKey, "")
                .orderByDesc(ResumeEntity::getUploadedAt, ResumeEntity::getId);
    }

    /**
     * 删除简历及其所有关联数据
     */
    @Transactional
    public ResumeEntity deleteResume(Long accountId, Long id) {
        ResumeEntity resume = requireOwned(accountId, id);
        if (resumeMapper.delete(forAccount(accountId).eq(ResumeEntity::getId, id)) != 1) {
            throw new BusinessException(ErrorCode.RESUME_NOT_FOUND, "简历不存在");
        }

        log.info("简历已删除: id={}, filename={}", id, resume.getOriginalFilename());
        return resume;
    }

    private LambdaQueryWrapper<ResumeEntity> forAccount(Long accountId) {
        return new LambdaQueryWrapper<ResumeEntity>().eq(ResumeEntity::getAccountId, accountId);
    }

    /**
     * 更新简历分析状态
     *
     * @param resumeId 简历ID
     * @param status 新状态
     * @param error 错误信息（失败时）
     */
    @Transactional
    public void updateAnalyzeStatus(Long resumeId, AsyncTaskStatus status, String error) {
        LambdaUpdateWrapper<ResumeEntity> update = new LambdaUpdateWrapper<>();
        update.eq(ResumeEntity::getId, resumeId)
                .set(ResumeEntity::getAnalyzeStatus, status.name())
                .set(ResumeEntity::getAnalyzeError, error)
                .set(ResumeEntity::getAnalyzeUpdatedAt, LocalDateTime.now());

        if (resumeMapper.update(null, update) != 1) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "更新分析状态失败");
        }

        log.info("简历分析状态已更新: resumeId={}, status={}", resumeId, status);
    }

    /**
     * 保存简历分析结果
     */
    @Transactional
    public ResumeAnalysisEntity saveAnalysis(ResumeEntity resume, ResumeAnalysisResponse analysis) {
        return saveAnalysisInternal(resume, analysis);
    }

    /** 复用结果写入逻辑，由外部入口的方法决定事务边界。 */
    private ResumeAnalysisEntity saveAnalysisInternal(ResumeEntity resume, ResumeAnalysisResponse analysis) {
        try {
            ResumeAnalysisEntity entity = new ResumeAnalysisEntity();
            entity.setResumeId(resume.getId());
            entity.setOverallScore(analysis.overallScore());
            entity.setContentScore(analysis.scoreDetail().contentScore());
            entity.setStructureScore(analysis.scoreDetail().structureScore());
            entity.setSkillMatchScore(analysis.scoreDetail().skillMatchScore());
            entity.setExpressionScore(analysis.scoreDetail().expressionScore());
            entity.setProjectScore(analysis.scoreDetail().projectScore());
            entity.setSummary(analysis.summary());

            // 序列化 JSON 字段
            entity.setStrengthsJson(objectMapper.writeValueAsString(analysis.strengths()));
            entity.setSuggestionsJson(objectMapper.writeValueAsString(analysis.suggestions()));
            entity.setAnalyzedAt(LocalDateTime.now());

            if (analysisMapper.insert(entity) != 1) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR, "保存分析结果失败");
            }

            log.info("简历分析结果已保存: analysisId={}, resumeId={}, score={}",
                    entity.getId(), resume.getId(), analysis.overallScore());

            return entity;
        } catch (Exception e) {
            log.error("保存简历分析结果失败", e);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "保存分析结果失败");
        }
    }

    /**
     * 获取简历的最新分析结果
     */
    public Optional<ResumeAnalysisEntity> getLatestAnalysis(Long resumeId) {
        LambdaQueryWrapper<ResumeAnalysisEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(ResumeAnalysisEntity::getResumeId, resumeId)
               .orderByDesc(ResumeAnalysisEntity::getAnalyzedAt)
               .last("LIMIT 1");
        return Optional.ofNullable(analysisMapper.selectOne(wrapper));
    }

    /**
     * 获取简历的所有分析记录，按时间倒序
     */
    public List<ResumeAnalysisEntity> findAnalysesByResumeId(Long resumeId) {
        LambdaQueryWrapper<ResumeAnalysisEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(ResumeAnalysisEntity::getResumeId, resumeId)
               .orderByDesc(ResumeAnalysisEntity::getAnalyzedAt);
        return analysisMapper.selectList(wrapper);
    }

    /** 原子领取待处理任务，重复消息和多实例只有一个能够取得执行权。 */
    @Transactional
    public boolean claimAnalysis(Long id, String attemptId) {
        return resumeMapper.update(null, new LambdaUpdateWrapper<ResumeEntity>()
                .eq(ResumeEntity::getId, id)
                .eq(ResumeEntity::getAnalyzeStatus, AsyncTaskStatus.PENDING.name())
                .set(ResumeEntity::getAnalyzeStatus, AsyncTaskStatus.PROCESSING.name())
                .set(ResumeEntity::getAnalyzeAttemptId, attemptId)
                .set(ResumeEntity::getAnalyzeError, null)
                .set(ResumeEntity::getAnalyzeUpdatedAt, LocalDateTime.now())) == 1;
    }

    /** 仅为当前仍在运行的执行者续期，旧执行者和终态任务不能刷新时间。 */
    @Transactional
    public boolean renewAnalysis(Long id, String attemptId) {
        return resumeMapper.update(null, ownedTask(id, attemptId)
                .set(ResumeEntity::getAnalyzeUpdatedAt, LocalDateTime.now())) == 1;
    }

    /** 只有当前执行者能写入结果；结果与完成状态在同一事务提交。 */
    @Transactional
    public boolean completeAnalysis(Long id, String attemptId, ResumeAnalysisResponse analysis) {
        if (resumeMapper.update(null, ownedTask(id, attemptId)
                .set(ResumeEntity::getAnalyzeStatus, AsyncTaskStatus.COMPLETED.name())
                .set(ResumeEntity::getAnalyzeError, null)
                .set(ResumeEntity::getAnalyzeAttemptId, null)
                .set(ResumeEntity::getAnalyzeUpdatedAt, LocalDateTime.now())) != 1) {
            return false;
        }
        ResumeEntity resume = new ResumeEntity();
        resume.setId(id);
        saveAnalysisInternal(resume, analysis);
        return true;
    }

    /** 当前执行者失败后重置为待重试或最终失败，旧任务不得覆盖新结果。 */
    @Transactional
    public boolean failAnalysis(Long id, String attemptId, boolean retry) {
        return resumeMapper.update(null, ownedTask(id, attemptId)
                .set(ResumeEntity::getAnalyzeStatus,
                        retry ? AsyncTaskStatus.PENDING.name() : AsyncTaskStatus.FAILED.name())
                .set(ResumeEntity::getAnalyzeError, retry ? null : "简历分析失败，请稍后重新分析")
                .set(ResumeEntity::getAnalyzeAttemptId, null)
                .set(ResumeEntity::getAnalyzeUpdatedAt, LocalDateTime.now())) == 1;
    }

    /** 投递失败仅更新尚未被消费者领取的任务。 */
    @Transactional
    public void markEnqueueFailed(Long id) {
        resumeMapper.update(null, new LambdaUpdateWrapper<ResumeEntity>()
                .eq(ResumeEntity::getId, id)
                .eq(ResumeEntity::getAnalyzeStatus, AsyncTaskStatus.PENDING.name())
                .set(ResumeEntity::getAnalyzeStatus, AsyncTaskStatus.FAILED.name())
                .set(ResumeEntity::getAnalyzeError, "分析任务投递失败，请稍后重新分析")
                .set(ResumeEntity::getAnalyzeUpdatedAt, LocalDateTime.now()));
    }

    /** 手动重试清零恢复次数；已排队或正在分析时保持当前任务。 */
    @Transactional
    public boolean prepareReanalysis(Long accountId, Long id) {
        requireOwned(accountId, id);
        return resumeMapper.update(null, new LambdaUpdateWrapper<ResumeEntity>()
                .eq(ResumeEntity::getId, id)
                .eq(ResumeEntity::getAccountId, accountId)
                .in(ResumeEntity::getAnalyzeStatus, AsyncTaskStatus.COMPLETED.name(), AsyncTaskStatus.FAILED.name())
                .set(ResumeEntity::getAnalyzeStatus, AsyncTaskStatus.PENDING.name())
                .set(ResumeEntity::getAnalyzeError, null)
                .set(ResumeEntity::getAnalyzeAttemptId, null)
                .set(ResumeEntity::getAnalyzeRecoveryCount, 0)
                .set(ResumeEntity::getAnalyzeUpdatedAt, LocalDateTime.now())) == 1;
    }

    /** 有界恢复过期任务，条件更新时间防止多实例重复补投，并使旧执行权失效。 */
    @Transactional
    public List<Long> recoverStaleAnalyses(LocalDateTime pendingBefore, LocalDateTime processingBefore, int maxRecoveries) {
        List<ResumeEntity> stale = resumeMapper.selectList(new LambdaQueryWrapper<ResumeEntity>()
                .and(w -> w.eq(ResumeEntity::getAnalyzeStatus, AsyncTaskStatus.PENDING.name())
                        .lt(ResumeEntity::getAnalyzeUpdatedAt, pendingBefore))
                .or(w -> w.eq(ResumeEntity::getAnalyzeStatus, AsyncTaskStatus.PROCESSING.name())
                        .lt(ResumeEntity::getAnalyzeUpdatedAt, processingBefore))
                .orderByAsc(ResumeEntity::getAnalyzeUpdatedAt).last("LIMIT 10"));
        List<Long> ready = new java.util.ArrayList<>();
        for (ResumeEntity resume : stale) {
            int count = resume.getAnalyzeRecoveryCount() == null ? 0 : resume.getAnalyzeRecoveryCount();
            boolean exhausted = count >= maxRecoveries;
            int changed = resumeMapper.update(null, new LambdaUpdateWrapper<ResumeEntity>()
                    .eq(ResumeEntity::getId, resume.getId())
                    .eq(ResumeEntity::getAnalyzeStatus, resume.getAnalyzeStatus())
                    .eq(ResumeEntity::getAnalyzeUpdatedAt, resume.getAnalyzeUpdatedAt())
                    .set(ResumeEntity::getAnalyzeStatus,
                            exhausted ? AsyncTaskStatus.FAILED.name() : AsyncTaskStatus.PENDING.name())
                    .set(ResumeEntity::getAnalyzeAttemptId, null)
                    .set(ResumeEntity::getAnalyzeError, exhausted ? "自动恢复次数达到上限，请重新分析" : null)
                    .set(ResumeEntity::getAnalyzeRecoveryCount, exhausted ? count : count + 1)
                    .set(ResumeEntity::getAnalyzeUpdatedAt, LocalDateTime.now()));
            if (changed == 1 && !exhausted) ready.add(resume.getId());
        }
        return ready;
    }

    /** 限定当前处理任务的执行权，供完成与失败条件更新复用。 */
    private LambdaUpdateWrapper<ResumeEntity> ownedTask(Long id, String attemptId) {
        return new LambdaUpdateWrapper<ResumeEntity>()
                .eq(ResumeEntity::getId, id)
                .eq(ResumeEntity::getAnalyzeStatus, AsyncTaskStatus.PROCESSING.name())
                .eq(ResumeEntity::getAnalyzeAttemptId, attemptId);
    }
}
