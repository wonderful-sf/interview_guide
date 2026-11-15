package com.scnu.interview_guide.modules.knowledgebase.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import com.scnu.interview_guide.modules.knowledgebase.mapper.KnowledgeBaseMapper;
import com.scnu.interview_guide.modules.knowledgebase.mapper.KnowledgeBaseQuestionMapper;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseQuestionEntity;
import com.scnu.interview_guide.modules.knowledgebase.dto.QuestionBankDTO.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 题目生成任务的短事务：排队、领取、续期、失败与恢复，不调用 Redis 或模型。 */
@Service
@RequiredArgsConstructor
public class QuestionGenerationStateService {
    private final KnowledgeBaseMapper mapper;
    private final KnowledgeBaseQuestionMapper questions;
    private final tools.jackson.databind.ObjectMapper json;

    public record Task(Long kbId, String attemptId) { }

    /** 创建稳定任务编号和首个执行代次；正在生成时拒绝重复提交。 */
    @Transactional
    public Task prepare(Long id, GenerationConfig config) {
        var entity = mapper.findForUpdate(id);
        if (entity==null) throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
        if (!"COMPLETED".equals(entity.getVectorStatus())) throw new BusinessException(ErrorCode.BAD_REQUEST,"知识库尚未完成向量化");
        if ("QUEUED".equals(entity.getQuestionGenStatus()) || "PROCESSING".equals(entity.getQuestionGenStatus()))
            throw new BusinessException(ErrorCode.BAD_REQUEST,"知识库题目正在生成中，请勿重复提交");
        String attempt=UUID.randomUUID().toString();
        mapper.update(null, update(id).set(KnowledgeBaseEntity::getQuestionGenStatus,"QUEUED")
                .set(KnowledgeBaseEntity::getQuestionGenTaskId,UUID.randomUUID().toString())
                .set(KnowledgeBaseEntity::getQuestionGenAttemptId,attempt)
                .set(KnowledgeBaseEntity::getQuestionGenConfig,json.writeValueAsString(config))
                .set(KnowledgeBaseEntity::getQuestionGenUpdatedAt,LocalDateTime.now())
                .set(KnowledgeBaseEntity::getQuestionGenSavedCount,0).set(KnowledgeBaseEntity::getQuestionGenSkippedCount,0)
                .set(KnowledgeBaseEntity::getQuestionGenRecoveryCount,0)
                .set(KnowledgeBaseEntity::getQuestionGenMessage,null).set(KnowledgeBaseEntity::getQuestionGenError,null));
        return new Task(id,attempt);
    }

    /** 状态接口只读持久化结果，不重新投递或调用模型。 */
    public GenerationStatus getStatus(Long id) {
        var entity=mapper.selectById(id);
        if(entity==null) throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
        return new GenerationStatus(id,entity.getQuestionGenStatus(),entity.getQuestionGenTaskId(),
                entity.getQuestionGenConfig()==null ? null : json.readValue(entity.getQuestionGenConfig(),GenerationConfig.class),
                entity.getQuestionGenSavedCount(),entity.getQuestionGenSkippedCount(),entity.getQuestionGenMessage(),
                entity.getQuestionGenError(),entity.getQuestionGenUpdatedAt());
    }

    /** 只返回仍归当前代次拥有的文档快照，过期任务直接跳过。 */
    public KnowledgeBaseEntity current(Task task) {
        return mapper.selectOne(Wrappers.<KnowledgeBaseEntity>lambdaQuery().eq(KnowledgeBaseEntity::getId,task.kbId())
                .eq(KnowledgeBaseEntity::getQuestionGenStatus,"PROCESSING")
                .eq(KnowledgeBaseEntity::getQuestionGenAttemptId,task.attemptId()));
    }

    /** 同一短事务校验执行权、替换全库旧题、保存草稿与成功状态。 */
    @Transactional
    public boolean replaceQuestionsAndComplete(Task task, List<KnowledgeBaseQuestionEntity> generated,int skipped,String contentHash) {
        var entity=mapper.findForUpdate(task.kbId());
        if(entity==null || !"PROCESSING".equals(entity.getQuestionGenStatus()) || !task.attemptId().equals(entity.getQuestionGenAttemptId())) return false;
        if(!"COMPLETED".equals(entity.getVectorStatus()) || !java.util.Objects.equals(contentHash,entity.getFileHash()))
            throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_QUERY_FAILED,"生成期间知识库内容或状态已变更");
        questions.delete(Wrappers.<KnowledgeBaseQuestionEntity>lambdaQuery().eq(KnowledgeBaseQuestionEntity::getKnowledgeBaseId,task.kbId()));
        for(var q:generated) questions.insert(q);
        mapper.update(null,owned(task).set(KnowledgeBaseEntity::getQuestionGenStatus,"COMPLETED")
                .set(KnowledgeBaseEntity::getQuestionGenSavedCount,generated.size()).set(KnowledgeBaseEntity::getQuestionGenSkippedCount,skipped)
                .set(KnowledgeBaseEntity::getQuestionGenMessage,"已生成 "+generated.size()+" 道题，跳过 "+skipped+" 道无效或重复题")
                .set(KnowledgeBaseEntity::getQuestionGenError,null).set(KnowledgeBaseEntity::getQuestionGenUpdatedAt,LocalDateTime.now()));
        return true;
    }

    /** 只有当前代次且尚未领取的消息可以开始执行。 */
    @Transactional
    public boolean claim(Task task) {
        return mapper.update(null, pending(task).set(KnowledgeBaseEntity::getQuestionGenStatus, "PROCESSING")
                .set(KnowledgeBaseEntity::getQuestionGenUpdatedAt, LocalDateTime.now())) == 1;
    }

    /** 只续期当前执行者；返回 false 表示任务已删除、完成或被恢复。 */
    @Transactional
    public boolean renew(Task task) {
        return mapper.update(null, owned(task)
                .set(KnowledgeBaseEntity::getQuestionGenUpdatedAt, LocalDateTime.now())) == 1;
    }

    /** 当前执行失败；可重试时更换代次，使所有旧消息失效。 */
    @Transactional
    public Task fail(Task task, boolean retry) {
        String next = retry ? UUID.randomUUID().toString() : null;
        int changed = mapper.update(null, owned(task)
                .set(KnowledgeBaseEntity::getQuestionGenStatus, retry ? "QUEUED" : "FAILED")
                .set(KnowledgeBaseEntity::getQuestionGenAttemptId, next)
                .set(KnowledgeBaseEntity::getQuestionGenError, retry ? null : "题目生成失败，请稍后重新生成")
                .set(KnowledgeBaseEntity::getQuestionGenUpdatedAt, LocalDateTime.now()));
        return changed == 1 && retry ? new Task(task.kbId(), next) : null;
    }

    /** 投递失败仅影响本次尚未被领取的代次，不能覆盖新任务。 */
    @Transactional
    public void enqueueFailed(Task task) {
        mapper.update(null, pending(task).set(KnowledgeBaseEntity::getQuestionGenStatus, "FAILED")
                .set(KnowledgeBaseEntity::getQuestionGenAttemptId, null)
                .set(KnowledgeBaseEntity::getQuestionGenError, "题目生成任务投递失败，请重新生成")
                .set(KnowledgeBaseEntity::getQuestionGenUpdatedAt, LocalDateTime.now()));
    }

    /** 每轮最多恢复十个失联任务；比较旧时间与代次，防止覆盖心跳或其他实例。 */
    @Transactional
    public List<Task> recover(LocalDateTime pendingBefore, LocalDateTime processingBefore, int maxRecoveries) {
        var stale = mapper.selectList(Wrappers.<KnowledgeBaseEntity>lambdaQuery()
                .select(KnowledgeBaseEntity::getId, KnowledgeBaseEntity::getQuestionGenStatus,
                        KnowledgeBaseEntity::getQuestionGenAttemptId, KnowledgeBaseEntity::getQuestionGenUpdatedAt,
                        KnowledgeBaseEntity::getQuestionGenRecoveryCount)
                .and(w -> w.eq(KnowledgeBaseEntity::getQuestionGenStatus, "QUEUED")
                        .lt(KnowledgeBaseEntity::getQuestionGenUpdatedAt, pendingBefore))
                .or(w -> w.eq(KnowledgeBaseEntity::getQuestionGenStatus, "PROCESSING")
                        .lt(KnowledgeBaseEntity::getQuestionGenUpdatedAt, processingBefore))
                .orderByAsc(KnowledgeBaseEntity::getQuestionGenUpdatedAt).last("LIMIT 10"));
        List<Task> ready = new ArrayList<>();
        for (var entity : stale) {
            int count = entity.getQuestionGenRecoveryCount();
            boolean exhausted = count >= maxRecoveries;
            String next = exhausted ? null : UUID.randomUUID().toString();
            var condition = update(entity.getId())
                    .eq(KnowledgeBaseEntity::getQuestionGenStatus, entity.getQuestionGenStatus())
                    .eq(KnowledgeBaseEntity::getQuestionGenUpdatedAt, entity.getQuestionGenUpdatedAt());
            if (entity.getQuestionGenAttemptId() == null) condition.isNull(KnowledgeBaseEntity::getQuestionGenAttemptId);
            else condition.eq(KnowledgeBaseEntity::getQuestionGenAttemptId, entity.getQuestionGenAttemptId());
            int changed = mapper.update(null, condition
                    .set(KnowledgeBaseEntity::getQuestionGenStatus, exhausted ? "FAILED" : "QUEUED")
                    .set(KnowledgeBaseEntity::getQuestionGenAttemptId, next)
                    .set(KnowledgeBaseEntity::getQuestionGenRecoveryCount, exhausted ? count : count + 1)
                    .set(KnowledgeBaseEntity::getQuestionGenError, exhausted ? "自动恢复次数达到上限，请重新生成题目" : null)
                    .set(KnowledgeBaseEntity::getQuestionGenUpdatedAt, LocalDateTime.now()));
            if (changed == 1 && !exhausted) ready.add(new Task(entity.getId(), next));
        }
        return ready;
    }

    /** 按文档编号建立条件更新。 */
    private LambdaUpdateWrapper<KnowledgeBaseEntity> update(Long id) {
        return Wrappers.<KnowledgeBaseEntity>lambdaUpdate().eq(KnowledgeBaseEntity::getId, id);
    }

    /** 限定本次待领取任务。 */
    private LambdaUpdateWrapper<KnowledgeBaseEntity> pending(Task task) {
        return update(task.kbId()).eq(KnowledgeBaseEntity::getQuestionGenStatus, "QUEUED")
                .eq(KnowledgeBaseEntity::getQuestionGenAttemptId, task.attemptId());
    }

    /** 限定本次正在执行的任务。 */
    private LambdaUpdateWrapper<KnowledgeBaseEntity> owned(Task task) {
        return update(task.kbId()).eq(KnowledgeBaseEntity::getQuestionGenStatus, "PROCESSING")
                .eq(KnowledgeBaseEntity::getQuestionGenAttemptId, task.attemptId());
    }
}
