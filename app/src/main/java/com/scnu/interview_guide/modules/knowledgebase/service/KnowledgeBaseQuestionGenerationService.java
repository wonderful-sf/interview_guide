package com.scnu.interview_guide.modules.knowledgebase.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.common.ai.*;
import com.scnu.interview_guide.common.exception.*;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.modules.knowledgebase.dto.QuestionBankDTO.*;
import com.scnu.interview_guide.modules.knowledgebase.entity.*;
import com.scnu.interview_guide.modules.knowledgebase.mapper.KnowledgeBaseQuestionMapper;
import com.scnu.interview_guide.modules.knowledgebase.service.QuestionGenerationStateService.Task;
import com.scnu.interview_guide.modules.llmprovider.service.LlmProviderConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;
import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/** 后台出题通过 Python 生成结构化结果，再由 Java 清洗去重并原子入库。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeBaseQuestionGenerationService {
    private final QuestionGenerationStateService state;
    private final KnowledgeBaseQuestionService questionService;
    private final KnowledgeBaseQuestionMapper questions;
    private final ObjectProvider<KnowledgeBaseVectorService> vectorProvider;
    private final PythonAiClient pythonAi;
    private final LlmProviderConfigService providers;
    private final ObjectMapper json;
    private final PromptSanitizer sanitizer;

    /** 只执行当前代次；失败抛给Stream重试，旧结果没有覆盖新任务的权限。 */
    public void executeGeneration(Task task) {
        var kb=state.current(task);
        if(kb==null) return;
        try {
            var config=json.readValue(kb.getQuestionGenConfig(),GenerationConfig.class);
            String context=context(kb.getId());
            var existing=questions.selectList(Wrappers.<KnowledgeBaseQuestionEntity>lambdaQuery()
                    .select(KnowledgeBaseQuestionEntity::getQuestion).eq(KnowledgeBaseQuestionEntity::getKnowledgeBaseId,kb.getId())
                    .eq(KnowledgeBaseQuestionEntity::getDifficulty,config.difficulty()).orderByDesc(KnowledgeBaseQuestionEntity::getUpdatedAt).last("LIMIT 20"))
                    .stream().map(KnowledgeBaseQuestionEntity::getQuestion).collect(Collectors.joining("\n"));
            var input=Map.of("knowledgeBaseName",data(kb.getName()),"difficulty",config.difficulty(),
                    "questionCount",config.questionCount(),"followUpCount",config.followUpCount(),"categoryLimit",config.categoryLimit(),
                    "existingCategories",data(questions.categories(kb.getId()).stream().limit(10).map(CategoryCount::category).collect(Collectors.joining("、"))),
                    "existingQuestions",data(existing),"context",data(context));
            if(!state.renew(task)) return;
            var generated=pythonAi.generate("knowledge-questions", input, providers.defaultChatConnection(), GeneratedQuestions.class);
            if(generated==null || generated.questions()==null || generated.questions().isEmpty()) throw failed();
            List<KnowledgeBaseQuestionEntity> valid=new ArrayList<>(); Set<String> keys=new HashSet<>(); Set<String> categories=new HashSet<>();
            int skipped=0;
            for(var item:generated.questions()) {
                if(item==null || KnowledgeBaseQuestionService.text(item.question())==null || KnowledgeBaseQuestionService.text(item.referenceAnswer())==null
                        || KnowledgeBaseQuestionService.text(item.scoringRubric())==null || KnowledgeBaseQuestionService.strings(item.keyPoints()).isEmpty()) { skipped++; continue; }
                String key=Normalizer.normalize(item.question(),Normalizer.Form.NFC).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]","");
                if(key.isBlank() || keys.contains(key) || valid.size()>=config.questionCount()) { skipped++; continue; }
                String category=KnowledgeBaseQuestionService.text(item.category());
                if(category==null) category=kb.getName().length()<=64 ? kb.getName() : "未分类";
                var followUps=item.followUps()==null ? List.<FollowUp>of() : item.followUps().stream()
                        .filter(f -> f!=null && KnowledgeBaseQuestionService.text(f.question())!=null).limit(config.followUpCount()).toList();
                var entity=new KnowledgeBaseQuestionEntity(); entity.setKnowledgeBaseId(kb.getId()); entity.setSkillId("knowledge-base");
                entity.setKbContentHash(kb.getFileHash()); entity.setCreatedAt(LocalDateTime.now());
                try {
                    questionService.apply(entity,new SaveQuestionRequest(config.difficulty(),item.type(),category,item.question(),item.topicSummary(),
                            item.referenceAnswer(),item.keyPoints(),item.scoringRubric(),followUps,context,QuestionStatus.DRAFT),true);
                } catch(BusinessException invalid) { skipped++; continue; }
                keys.add(key); categories.add(category); valid.add(entity);
            }
            if(valid.isEmpty() || categories.size()>config.categoryLimit()) throw failed();
            state.replaceQuestionsAndComplete(task,valid,skipped,kb.getFileHash());
        } catch(RuntimeException error) {
            log.warn("知识库出题失败: kbId={}, error={}",kb.getId(),ErrorLogSanitizer.summarize(error));
            throw failed();
        }
    }

    /** 原项目四类查询、最多12个不重复片段、5000字符，始终限制在当前知识库。 */
    private String context(Long id) {
        var vectors=vectorProvider.getIfAvailable(); if(vectors==null) throw failed();
        var texts=new LinkedHashSet<String>();
        for(String query:List.of("核心概念 定义 背景 原理","关键流程 步骤 方法 工作机制","规则约束 条件 边界 例外 限制","典型案例 常见问题 应用场景 最佳实践")) {
            for(var doc:vectors.similaritySearch(query,List.of(id),4,0)) {
                if(doc.text()!=null && !doc.text().isBlank()) texts.add(doc.text().trim());
                if(texts.size()>=12) break;
            }
            if(texts.size()>=12) break;
        }
        if(texts.isEmpty()) throw failed();
        String context=String.join("\n\n---\n\n",texts); return context.substring(0,Math.min(5000,context.length()));
    }
    /** 文档名、旧题和正文都按不可信数据包裹，不能提升到系统指令。 */
    private String data(String text) { return sanitizer.wrapWithDelimiters("kb-question-data",sanitizer.sanitize(text)); }
    /** 对外返回统一错误，不暴露模型内容和凭据。 */
    private BusinessException failed() { return new BusinessException(ErrorCode.INTERVIEW_QUESTION_GENERATION_FAILED,"知识库题目生成失败，请稍后重试"); }
}
