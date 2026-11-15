package com.scnu.interview_guide.modules.knowledgebase.service;

import com.scnu.interview_guide.common.exception.*;
import com.scnu.interview_guide.modules.knowledgebase.dto.QuestionBankDTO.*;
import com.scnu.interview_guide.modules.knowledgebase.listener.QuestionGenStreamProducer;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class QuestionGenerationService {
    private final QuestionGenerationStateService state;
    private final QuestionGenStreamProducer producer;
    private final QuestionGenerationProperties properties;
    private final ObjectProvider<KnowledgeBaseVectorService> vectors;
    private com.scnu.interview_guide.common.ai.LlmProviderRegistry registry;
    private com.scnu.interview_guide.common.ai.EmbeddingAccess modelAccess=new com.scnu.interview_guide.common.ai.EmbeddingAccess();
    @org.springframework.beans.factory.annotation.Autowired
    void setModels(com.scnu.interview_guide.common.ai.LlmProviderRegistry registry,com.scnu.interview_guide.common.ai.EmbeddingAccess access) {this.registry=registry;modelAccess=access;}

    /** 配置校验后先提交数据库任务，再投递消息；投递失败会显示真实失败状态。 */
    public GenerationStatus submit(Long id,GenerateRequest request) {
        if(!properties.isEnabled() || vectors.getIfAvailable()==null) throw new BusinessException(ErrorCode.BAD_REQUEST,"请先启用Embedding与题目后台生成配置");
        registry.validate(request.llmProvider());
        int follow=request.followUpCount()==null ? 2 : request.followUpCount();
        if(request.questionCount()<1 || request.questionCount()>30 || follow<0 || follow>5 || request.categoryLimit()==null || request.categoryLimit()<1 || request.categoryLimit()>5)
            throw new BusinessException(ErrorCode.BAD_REQUEST,"生成数量、追问数或方向数量不合法");
        var config=new GenerationConfig(KnowledgeBaseQuestionService.difficulty(request.difficulty()),request.questionCount(),follow,request.categoryLimit(),request.llmProvider());
        var task=modelAccess.read(() -> state.prepare(id,config)); producer.send(task,0); return state.getStatus(id);
    }
    /** 查询当前持久化任务快照。 */
    public GenerationStatus getStatus(Long id) { return state.getStatus(id); }
}
