package com.scnu.interview_guide.modules.knowledgebase.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.knowledgebase.dto.*;
import com.scnu.interview_guide.modules.knowledgebase.entity.*;
import com.scnu.interview_guide.modules.knowledgebase.mapper.KnowledgeBaseMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** 列表、分类、关键词搜索与统计，不触发解析或模型请求。 */
@Service
@RequiredArgsConstructor
public class KnowledgeBaseListService {
    private final KnowledgeBaseMapper mapper;
    private final KnowledgeBasePersistenceService persistence;

    /** 查询元数据列表；排序在数据库完成，查询时不加载大段正文。 */
    public List<KnowledgeBaseListItemDTO> listKnowledgeBases(String status, String sortBy) {
        var query = metadataQuery();
        if (status != null && !status.isBlank()) {
            VectorStatus parsed;
            try { parsed = VectorStatus.valueOf(status.trim().toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException e) { throw new BusinessException(ErrorCode.BAD_REQUEST, "无效的向量化状态"); }
            query.eq(KnowledgeBaseEntity::getVectorStatus, parsed.name());
        }
        switch (sortBy == null ? "time" : sortBy.toLowerCase(Locale.ROOT)) {
            case "size" -> query.orderByDesc(KnowledgeBaseEntity::getFileSize);
            case "access" -> query.orderByDesc(KnowledgeBaseEntity::getAccessCount);
            case "question" -> query.orderByDesc(KnowledgeBaseEntity::getQuestionCount);
            default -> { /* 与原项目一致，未知排序回退为上传时间。 */ }
        }
        return items(query.orderByDesc(KnowledgeBaseEntity::getUploadedAt, KnowledgeBaseEntity::getId));
    }

    /** 详情只读取元数据，刷新页面不增加访问次数。 */
    public KnowledgeBaseListItemDTO getKnowledgeBase(Long id) {
        var entity = mapper.selectOne(metadataQuery().eq(KnowledgeBaseEntity::getId, id));
        if (entity == null) throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
        return KnowledgeBaseListItemDTO.from(entity);
    }

    /** 按需读取解析后的正文，列表仍只返回文件元数据。 */
    public String getDocumentText(Long id) {
        var entity = mapper.selectOne(Wrappers.<KnowledgeBaseEntity>lambdaQuery()
                .select(KnowledgeBaseEntity::getDocumentText).eq(KnowledgeBaseEntity::getId, id));
        if (entity == null) throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
        return entity.getDocumentText();
    }

    /** 下载使用存储键和原始文件名，不通过公开 URL 再请求。 */
    public KnowledgeBaseEntity getEntityForDownload(Long id) {
        var entity = mapper.selectOne(metadataQuery().eq(KnowledgeBaseEntity::getId, id));
        if (entity == null) throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
        return entity;
    }

    /** 列出实际使用的非空分类。 */
    public List<String> getAllCategories() { return mapper.findCategories(); }

    /** 按分类查询；空分类对应数据库 NULL。 */
    public List<KnowledgeBaseListItemDTO> listByCategory(String category) {
        String normalized = KnowledgeBaseUploadService.normalize(category, 100, "分类");
        var query = metadataQuery();
        if (normalized == null) query.isNull(KnowledgeBaseEntity::getCategory);
        else query.eq(KnowledgeBaseEntity::getCategory, normalized);
        return items(query.orderByDesc(KnowledgeBaseEntity::getUploadedAt, KnowledgeBaseEntity::getId));
    }

    /** 分类变更委托事务服务，null 可真正清空分类。 */
    public void updateCategory(Long id, String category) {
        persistence.updateCategory(id, KnowledgeBaseUploadService.normalize(category, 100, "分类"));
    }

    /** 按名称、原文件名、分类做关键词包含搜索；这是 SQL 搜索，不是语义检索。 */
    public List<KnowledgeBaseListItemDTO> search(String keyword) {
        if (keyword == null || keyword.isBlank()) return listKnowledgeBases(null, null);
        String value = keyword.trim().toLowerCase(Locale.ROOT);
        // 使用绑定参数和 strpos，用户输入 %、_ 不会变成通配符。
        return items(metadataQuery().apply("(strpos(lower(name),{0})>0 OR strpos(lower(original_filename),{0})>0 "
                        + "OR strpos(lower(COALESCE(category,'')),{0})>0)", value)
                .orderByDesc(KnowledgeBaseEntity::getUploadedAt, KnowledgeBaseEntity::getId));
    }

    /** 按选择顺序返回知识库名称，不加载正文；重复ID只保留一次。 */
    public List<String> getKnowledgeBaseNames(List<Long> ids) {
        Map<Long, String> names = mapper.selectList(Wrappers.<KnowledgeBaseEntity>lambdaQuery()
                        .select(KnowledgeBaseEntity::getId, KnowledgeBaseEntity::getName)
                        .in(KnowledgeBaseEntity::getId, ids)).stream()
                .collect(Collectors.toMap(KnowledgeBaseEntity::getId, KnowledgeBaseEntity::getName));
        if (names.size() != ids.stream().distinct().count()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "选中的知识库已不存在，请刷新后重试");
        }
        return ids.stream().distinct().map(names::get).toList();
    }

    /** 汇总文档、提问参与次数和访问量。 */
    public KnowledgeBaseStatsDTO getStatistics() {
        return new KnowledgeBaseStatsDTO(mapper.selectCount(null), mapper.sumQuestionCount(), mapper.sumAccessCount(),
                mapper.selectCount(Wrappers.<KnowledgeBaseEntity>lambdaQuery()
                        .eq(KnowledgeBaseEntity::getVectorStatus, VectorStatus.COMPLETED.name())),
                mapper.selectCount(Wrappers.<KnowledgeBaseEntity>lambdaQuery()
                        .eq(KnowledgeBaseEntity::getVectorStatus, VectorStatus.PROCESSING.name())));
    }

    /** 统一排除正文列，避免列表查询把所有文档正文载入内存。 */
    private LambdaQueryWrapper<KnowledgeBaseEntity> metadataQuery() {
        return Wrappers.<KnowledgeBaseEntity>lambdaQuery().select(KnowledgeBaseEntity.class,
                field -> !field.getProperty().equals("documentText"));
    }

    /** 将数据库记录转为对外元数据。 */
    private List<KnowledgeBaseListItemDTO> items(LambdaQueryWrapper<KnowledgeBaseEntity> query) {
        return mapper.selectList(query).stream().map(KnowledgeBaseListItemDTO::from).toList();
    }
}
