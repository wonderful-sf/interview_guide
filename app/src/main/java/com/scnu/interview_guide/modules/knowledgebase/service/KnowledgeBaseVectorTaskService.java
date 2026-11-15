package com.scnu.interview_guide.modules.knowledgebase.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import com.scnu.interview_guide.modules.knowledgebase.mapper.KnowledgeBaseMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 向量任务的短事务：排队、领取、续期、失败与恢复，不调用 Redis 或模型。 */
@Service
@RequiredArgsConstructor
public class KnowledgeBaseVectorTaskService {
    private final KnowledgeBaseMapper mapper;

    public record Task(Long kbId, String attemptId) { }

    /** 终态文档创建新代次；排队或处理中幂等返回 null。 */
    @Transactional
    public Task prepare(Long id) {
        var entity = mapper.findForUpdate(id);
        if (entity == null) throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
        if ("PENDING".equals(entity.getVectorStatus()) || "PROCESSING".equals(entity.getVectorStatus())) return null;
        String attempt = UUID.randomUUID().toString();
        mapper.update(null, update(id).set(KnowledgeBaseEntity::getVectorStatus, "PENDING")
                .set(KnowledgeBaseEntity::getVectorAttemptId, attempt)
                .set(KnowledgeBaseEntity::getVectorUpdatedAt, LocalDateTime.now())
                .set(KnowledgeBaseEntity::getVectorRecoveryCount, 0)
                .set(KnowledgeBaseEntity::getVectorError, null));
        return new Task(id, attempt);
    }

    /** 只有当前代次且尚未领取的消息可以开始执行。 */
    @Transactional
    public boolean claim(Task task) {
        return mapper.update(null, pending(task).set(KnowledgeBaseEntity::getVectorStatus, "PROCESSING")
                .set(KnowledgeBaseEntity::getVectorUpdatedAt, LocalDateTime.now())) == 1;
    }

    /** 只续期当前执行者；返回 false 表示任务已删除、完成或被恢复。 */
    @Transactional
    public boolean renew(Task task) {
        return mapper.update(null, owned(task)
                .set(KnowledgeBaseEntity::getVectorUpdatedAt, LocalDateTime.now())) == 1;
    }

    /** 当前执行失败；可重试时更换代次，使所有旧消息失效。 */
    @Transactional
    public Task fail(Task task, boolean retry) {
        String next = retry ? UUID.randomUUID().toString() : null;
        int changed = mapper.update(null, owned(task)
                .set(KnowledgeBaseEntity::getVectorStatus, retry ? "PENDING" : "FAILED")
                .set(KnowledgeBaseEntity::getVectorAttemptId, next)
                .set(KnowledgeBaseEntity::getVectorError, retry ? null : "向量化失败，请稍后重新向量化")
                .set(KnowledgeBaseEntity::getVectorUpdatedAt, LocalDateTime.now()));
        return changed == 1 && retry ? new Task(task.kbId(), next) : null;
    }

    /** 投递失败仅影响本次尚未被领取的代次，不能覆盖新任务。 */
    @Transactional
    public void enqueueFailed(Task task) {
        mapper.update(null, pending(task).set(KnowledgeBaseEntity::getVectorStatus, "FAILED")
                .set(KnowledgeBaseEntity::getVectorAttemptId, null)
                .set(KnowledgeBaseEntity::getVectorError, "向量任务投递失败，请重新向量化")
                .set(KnowledgeBaseEntity::getVectorUpdatedAt, LocalDateTime.now()));
    }

    /** 每轮最多恢复十个失联任务；比较旧时间与代次，防止覆盖心跳或其他实例。 */
    @Transactional
    public List<Task> recover(LocalDateTime pendingBefore, LocalDateTime processingBefore, int maxRecoveries) {
        var stale = mapper.selectList(Wrappers.<KnowledgeBaseEntity>lambdaQuery()
                .select(KnowledgeBaseEntity::getId, KnowledgeBaseEntity::getVectorStatus,
                        KnowledgeBaseEntity::getVectorAttemptId, KnowledgeBaseEntity::getVectorUpdatedAt,
                        KnowledgeBaseEntity::getVectorRecoveryCount)
                .and(w -> w.eq(KnowledgeBaseEntity::getVectorStatus, "PENDING")
                        .lt(KnowledgeBaseEntity::getVectorUpdatedAt, pendingBefore))
                .or(w -> w.eq(KnowledgeBaseEntity::getVectorStatus, "PROCESSING")
                        .lt(KnowledgeBaseEntity::getVectorUpdatedAt, processingBefore))
                .orderByAsc(KnowledgeBaseEntity::getVectorUpdatedAt).last("LIMIT 10"));
        List<Task> ready = new ArrayList<>();
        for (var entity : stale) {
            int count = entity.getVectorRecoveryCount();
            boolean exhausted = count >= maxRecoveries;
            String next = exhausted ? null : UUID.randomUUID().toString();
            var condition = update(entity.getId())
                    .eq(KnowledgeBaseEntity::getVectorStatus, entity.getVectorStatus())
                    .eq(KnowledgeBaseEntity::getVectorUpdatedAt, entity.getVectorUpdatedAt());
            if (entity.getVectorAttemptId() == null) condition.isNull(KnowledgeBaseEntity::getVectorAttemptId);
            else condition.eq(KnowledgeBaseEntity::getVectorAttemptId, entity.getVectorAttemptId());
            int changed = mapper.update(null, condition
                    .set(KnowledgeBaseEntity::getVectorStatus, exhausted ? "FAILED" : "PENDING")
                    .set(KnowledgeBaseEntity::getVectorAttemptId, next)
                    .set(KnowledgeBaseEntity::getVectorRecoveryCount, exhausted ? count : count + 1)
                    .set(KnowledgeBaseEntity::getVectorError, exhausted ? "自动恢复次数达到上限，请重新向量化" : null)
                    .set(KnowledgeBaseEntity::getVectorUpdatedAt, LocalDateTime.now()));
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
        return update(task.kbId()).eq(KnowledgeBaseEntity::getVectorStatus, "PENDING")
                .eq(KnowledgeBaseEntity::getVectorAttemptId, task.attemptId());
    }

    /** 限定本次正在执行的任务。 */
    private LambdaUpdateWrapper<KnowledgeBaseEntity> owned(Task task) {
        return update(task.kbId()).eq(KnowledgeBaseEntity::getVectorStatus, "PROCESSING")
                .eq(KnowledgeBaseEntity::getVectorAttemptId, task.attemptId());
    }
}
