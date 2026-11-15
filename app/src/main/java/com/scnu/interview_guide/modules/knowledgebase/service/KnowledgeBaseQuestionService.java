package com.scnu.interview_guide.modules.knowledgebase.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.common.exception.*;
import com.scnu.interview_guide.modules.knowledgebase.dto.QuestionBankDTO.*;
import com.scnu.interview_guide.modules.knowledgebase.entity.*;
import com.scnu.interview_guide.modules.knowledgebase.mapper.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.*;

/** 题目维护，不调用模型；写入先锁知识库，与生成替换保持相同锁顺序。 */
@Service
@RequiredArgsConstructor
public class KnowledgeBaseQuestionService {
    private final KnowledgeBaseQuestionMapper questions;
    private final KnowledgeBaseMapper knowledgeBases;
    private final KnowledgeBaseListService listService;
    private final ObjectMapper json;

    /** 按范围、状态、方向、难度与关键词组合查询，匹配在数据库执行。 */
    public List<QuestionDTO> listQuestions(Long id, QuestionStatus status, String category, String difficulty, String keyword) {
        var kb = listService.getKnowledgeBase(id);
        var query = Wrappers.<KnowledgeBaseQuestionEntity>lambdaQuery().eq(KnowledgeBaseQuestionEntity::getKnowledgeBaseId,id);
        if (status != null) query.eq(KnowledgeBaseQuestionEntity::getStatus,status.name());
        if (text(category) != null) query.eq(KnowledgeBaseQuestionEntity::getCategory,category.trim());
        if (text(difficulty) != null) query.eq(KnowledgeBaseQuestionEntity::getDifficulty, difficulty(difficulty));
        if (text(keyword) != null) query.apply("(strpos(lower(question),{0})>0 OR strpos(lower(COALESCE(reference_answer,'')),{0})>0 "
                + "OR strpos(lower(COALESCE(scoring_rubric,'')),{0})>0 OR strpos(lower(COALESCE(topic_summary,'')),{0})>0 "
                + "OR strpos(lower(category),{0})>0)",keyword.trim().toLowerCase(Locale.ROOT));
        return questions.selectList(query.orderByDesc(KnowledgeBaseQuestionEntity::getUpdatedAt,KnowledgeBaseQuestionEntity::getId))
                .stream().map(q -> dto(q,kb.name())).toList();
    }

    /** 返回已有方向与题目数量，包含草稿与归档，供维护页面使用。 */
    public List<CategoryCount> listCategories(Long id) { listService.getKnowledgeBase(id); return questions.categories(id); }

    /** 手工新增默认草稿，来源内容哈希来自当前文档。 */
    @Transactional
    public QuestionDTO createQuestion(Long id, SaveQuestionRequest request) {
        var kb = lockKnowledgeBase(id);
        var q = new KnowledgeBaseQuestionEntity(); q.setKnowledgeBaseId(id); q.setSkillId("knowledge-base");
        q.setKbContentHash(kb.getFileHash()); q.setCreatedAt(LocalDateTime.now());
        apply(q,request,true); questions.insert(q); return dto(q,kb.getName());
    }

    /** null字段保留旧值，空字符串可清空可选文本，必填题干与方向不得清空。 */
    @Transactional
    public QuestionDTO updateQuestion(Long id, SaveQuestionRequest request) {
        var q = lockedQuestion(id); apply(q,request,false); questions.updateById(q);
        return dto(q,listService.getKnowledgeBase(q.getKnowledgeBaseId()).name());
    }

    /** 切换草稿、启用、归档或过期状态，不生成新内容。 */
    @Transactional
    public QuestionDTO updateStatus(Long id, QuestionStatus status) {
        if (status == null) throw bad("题目状态不能为空");
        var q = lockedQuestion(id); q.setStatus(status.name()); q.setUpdatedAt(LocalDateTime.now()); questions.updateById(q);
        return dto(q,listService.getKnowledgeBase(q.getKnowledgeBaseId()).name());
    }

    /** 删除单题；所属知识库删除时由外键级联清理。 */
    @Transactional
    public void deleteQuestion(Long id) { var q = lockedQuestion(id); questions.deleteById(q.getId()); }

    /** 为AI生成复用同一套字段清洗及DTO转换，列表字段不静默丢弃损坏数据。 */
    public QuestionDTO dto(KnowledgeBaseQuestionEntity q, String name) {
        return new QuestionDTO(q.getId(),q.getKnowledgeBaseId(),name,q.getSkillId(),q.getDifficulty(),q.getType(),q.getCategory(),
                q.getQuestion(),q.getTopicSummary(),q.getReferenceAnswer(),json.readValue(q.getKeyPointsJson(),new TypeReference<List<String>>(){}),
                q.getScoringRubric(),json.readValue(q.getFollowUpsJson(),new TypeReference<List<FollowUp>>(){}),q.getSourceContext(),q.getStatus(),q.getCreatedAt(),q.getUpdatedAt());
    }

    /** 统一创建/编辑字段规则；生成结果也通过此规则落库。 */
    public void apply(KnowledgeBaseQuestionEntity q, SaveQuestionRequest r, boolean create) {
        if (r == null) throw bad("题目不能为空");
        if (create || r.difficulty()!=null) q.setDifficulty(difficulty(r.difficulty()));
        if (create || r.category()!=null) q.setCategory(required(r.category(),64,"面试方向"));
        if (create || r.question()!=null) q.setQuestion(required(r.question(),20000,"题干"));
        if (create || r.type()!=null) q.setType(optional(r.type(),64,"类型"));
        if (create || r.topicSummary()!=null) q.setTopicSummary(optional(r.topicSummary(),300,"摘要"));
        if (create || r.referenceAnswer()!=null) q.setReferenceAnswer(text(r.referenceAnswer()));
        if (create || r.scoringRubric()!=null) q.setScoringRubric(text(r.scoringRubric()));
        if (create || r.sourceContext()!=null) q.setSourceContext(text(r.sourceContext()));
        if (create || r.keyPoints()!=null) q.setKeyPointsJson(json.writeValueAsString(strings(r.keyPoints())));
        if (create || r.followUps()!=null) q.setFollowUpsJson(json.writeValueAsString(followUps(r.followUps(),5)));
        if (create || r.status()!=null) q.setStatus(r.status()==null ? "DRAFT" : r.status().name());
        q.setUpdatedAt(LocalDateTime.now());
    }

    /** 追问要求有题干；空白评分点过滤，数量不超过五条。 */
    public static List<FollowUp> followUps(List<FollowUp> values, int limit) {
        if (values == null) return List.of();
        if (values.size()>5) throw bad("每道主问题最多5个追问");
        return values.stream().limit(limit).map(f -> {
            if (f==null) throw bad("追问不能为空");
            return new FollowUp(required(f.question(),20000,"追问题干"),text(f.referenceAnswer()),strings(f.keyPoints()),text(f.scoringRubric()));
        }).toList();
    }

    /** 难度只接受前端三种枚举，缺省为mid。 */
    public static String difficulty(String value) {
        String result = text(value)==null ? "mid" : value.trim().toLowerCase(Locale.ROOT);
        if (!Set.of("junior","mid","senior").contains(result)) throw bad("题目难度不合法");
        return result;
    }

    /** 先读取所属编号，再锁父文档、重读题目，避免覆盖生成替换结果。 */
    private KnowledgeBaseQuestionEntity lockedQuestion(Long id) {
        var initial = questions.selectById(id);
        if (initial==null) throw new BusinessException(ErrorCode.INTERVIEW_QUESTION_NOT_FOUND);
        lockKnowledgeBase(initial.getKnowledgeBaseId());
        var current = questions.selectById(id);
        if (current==null) throw new BusinessException(ErrorCode.INTERVIEW_QUESTION_NOT_FOUND);
        return current;
    }
    /** 写操作的共同父行锁。 */
    private KnowledgeBaseEntity lockKnowledgeBase(Long id) {
        var kb=knowledgeBases.findForUpdate(id);
        if(kb==null) throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
        return kb;
    }
    /** 清理可选文本。 */
    public static String text(String value) { return value==null || value.isBlank() ? null : value.trim(); }
    /** 清理评分点。 */
    public static List<String> strings(List<String> values) { return values==null ? List.of() : values.stream().map(KnowledgeBaseQuestionService::text).filter(Objects::nonNull).toList(); }
    /** 限制可选文本长度。 */
    private static String optional(String value,int max,String field) { String result=text(value); if(result!=null && result.length()>max) throw bad(field+"过长"); return result; }
    /** 必填字段不得为空。 */
    private static String required(String value,int max,String field) { String result=optional(value,max,field); if(result==null) throw bad(field+"不能为空"); return result; }
    /** 统一输入错误。 */
    private static BusinessException bad(String message) { return new BusinessException(ErrorCode.BAD_REQUEST,message); }
}
