package com.scnu.interview_guide.modules.knowledgebase.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import com.scnu.interview_guide.modules.knowledgebase.entity.VectorStatus;
import com.scnu.interview_guide.modules.knowledgebase.mapper.KnowledgeBaseMapper;
import com.scnu.interview_guide.modules.knowledgebase.mapper.KnowledgeBaseVectorMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

/** 只管理短数据库事务，不在事务中解析文档或请求对象存储。 */
@Service
@RequiredArgsConstructor
public class KnowledgeBasePersistenceService {
    private final KnowledgeBaseMapper mapper;
    private final KnowledgeBaseVectorMapper vectorMapper;

    /** 根据文件内容哈希查找已有文档。 */
    public Optional<KnowledgeBaseEntity> findByHash(String hash) {
        return Optional.ofNullable(mapper.selectOne(Wrappers.<KnowledgeBaseEntity>lambdaQuery()
                .eq(KnowledgeBaseEntity::getFileHash, hash)));
    }

    /** 首次上传原子保存元数据与正文，未创建任务时状态为 NOT_INDEXED。 */
    @Transactional
    public KnowledgeBaseEntity save(KnowledgeBaseEntity entity) {
        LocalDateTime now = LocalDateTime.now();
        entity.setUploadedAt(now);
        entity.setLastAccessedAt(now);
        entity.setAccessCount(1);
        entity.setQuestionCount(0);
        entity.setVectorStatus(VectorStatus.NOT_INDEXED.name());
        entity.setChunkCount(0);
        mapper.insert(entity);
        return entity;
    }

    /** 重复上传只原子增加访问数，不修改已有名称、分类或正文。 */
    @Transactional
    public KnowledgeBaseEntity handleDuplicate(Long id) {
        if (mapper.incrementAccess(id) == 0) throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
        return mapper.selectById(id);
    }

    /** 更新分类；空白或 null 表示移入未分类。 */
    @Transactional
    public void updateCategory(Long id, String category) {
        int updated = mapper.update(null, Wrappers.<KnowledgeBaseEntity>lambdaUpdate()
                .eq(KnowledgeBaseEntity::getId, id).set(KnowledgeBaseEntity::getCategory, category));
        if (updated == 0) throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
    }

    /** 锁定并删除记录，返回待清理的文件键；远程删除由调用者在提交后执行。 */
    @Transactional
    public String deleteRecord(Long id) {
        KnowledgeBaseEntity entity = mapper.findForUpdate(id);
        if (entity == null) throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
        vectorMapper.deleteBySource(id.toString());
        mapper.deleteById(id);
        return entity.getStorageKey();
    }

    /** 锁定文档后原子替换正式向量并保存分块数；模型调用必须已在事务外完成。 */
    @Transactional
    public void activateVectorJob(Long id, String jobId, int chunkCount) {
        if (mapper.findForUpdate(id) == null) {
            throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
        }
        vectorMapper.deleteActive(id.toString());
        int activated = vectorMapper.activateJob(id.toString(), jobId);
        if (activated != chunkCount) {
            throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_VECTORIZATION_FAILED, "向量分块数量不一致");
        }
        mapper.update(null, Wrappers.<KnowledgeBaseEntity>lambdaUpdate()
                .eq(KnowledgeBaseEntity::getId, id)
                .set(KnowledgeBaseEntity::getChunkCount, chunkCount)
                .set(KnowledgeBaseEntity::getVectorStatus, VectorStatus.COMPLETED.name())
                .set(KnowledgeBaseEntity::getVectorError, null));
    }
}
