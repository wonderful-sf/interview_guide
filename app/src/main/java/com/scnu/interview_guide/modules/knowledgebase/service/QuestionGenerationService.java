package com.scnu.interview_guide.modules.knowledgebase.service;

import com.scnu.interview_guide.common.ai.EmbeddingAccess;
import com.scnu.interview_guide.common.exception.*;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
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
    private final PythonAiClient pythonAi;
    private final EmbeddingAccess modelAccess;

    /** 配置校验后先提交数据库任务，再投递消息；投递失败会显示真实失败状态。 */
    public GenerationStatus submit(Long id,GenerateRequest request) {
        if(!properties.isEnabled() || vectors.getIfAvailable()==null || !pythonAi.embeddingConfigured()) throw new BusinessException(ErrorCode.BAD_REQUEST,"请先配置向量模型并启用后台出题");
        int follow=request.followUpCount()==null ? 2 : request.followUpCount();
        if(request.questionCount()<1 || request.questionCount()>30 || follow<0 || follow>5 || request.categoryLimit()==null || request.categoryLimit()<1 || request.categoryLimit()>5)
            throw new BusinessException(ErrorCode.BAD_REQUEST,"生成数量、追问数或方向数量不合法");
        var config=new GenerationConfig(KnowledgeBaseQuestionService.difficulty(request.difficulty()),request.questionCount(),follow,request.categoryLimit(),null);
        var task=modelAccess.read(() -> state.prepare(id,config)); producer.send(task,0); return state.getStatus(id);
    }
    /** 查询当前持久化任务快照。 */
    public GenerationStatus getStatus(Long id) { return state.getStatus(id); }
}
