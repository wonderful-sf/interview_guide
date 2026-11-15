package com.scnu.interview_guide.modules.interview.service;

import com.scnu.interview_guide.common.exception.*;
import com.scnu.interview_guide.infrastructure.redis.InterviewSessionCache;
import com.scnu.interview_guide.modules.interview.dto.*;
import com.scnu.interview_guide.modules.interview.entity.InterviewSessionEntity;
import com.scnu.interview_guide.modules.interview.listener.EvaluateStreamProducer;
import com.scnu.interview_guide.modules.resume.service.ResumePersistenceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.*;

/** 会话编排：出题在事务外，交卷事务提交后再发布评估任务。 */
@Service
@RequiredArgsConstructor
public class InterviewSessionService {
    private final InterviewQuestionService questions;
    private final InterviewPersistenceService persistence;
    private final ResumePersistenceService resumes;
    private final InterviewSessionCache cache;
    private final EvaluateStreamProducer producer;
    private com.scnu.interview_guide.common.ai.LlmProviderRegistry registry;
    @org.springframework.beans.factory.annotation.Autowired
    void setRegistry(com.scnu.interview_guide.common.ai.LlmProviderRegistry registry) {this.registry=registry;}

    /** 根据幂等键或简历锁创建会话，刷新重试复用持久化结果。 */
    public InterviewSessionDTO createSession(CreateInterviewRequest request) {
        String identity = request.requestId() != null ? "request:" + request.requestId()
                : request.resumeId() != null ? "resume:" + request.resumeId() : UUID.randomUUID().toString();
        return cache.withCreationLock(identity, () -> {
            if (request.requestId() != null && request.resumeId() != null && !Boolean.TRUE.equals(request.forceCreate()))
                return cache.withCreationLock("resume:" + request.resumeId(), () -> createInternal(request));
            return createInternal(request);
        });
    }

    /** 先找可复用会话；有简历 ID 时使用数据库正文，避免前端传入不同版本。 */
    private InterviewSessionDTO createInternal(CreateInterviewRequest request) {
        registry.validate(request.llmProvider());
        var prior = persistence.findByRequestId(request.requestId());
        if (prior.isPresent()) return dto(prior.get());
        String text = request.resumeText() == null ? "" : request.resumeText();
        if (request.resumeId() != null) {
            var resume = resumes.findById(request.resumeId()).orElseThrow(() -> new BusinessException(ErrorCode.RESUME_NOT_FOUND));
            text = resume.getResumeText() == null ? "" : resume.getResumeText();
            if (!Boolean.TRUE.equals(request.forceCreate())) {
                var unfinished = persistence.findUnfinished(request.resumeId());
                if (unfinished.isPresent()) return dto(unfinished.get());
            }
        }
        if (request.difficulty() != null && !Set.of("junior", "mid", "senior").contains(request.difficulty()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "面试难度不正确");
        var generated = questions.generateQuestionsBySkill(request.llmProvider(), request.skillId(), request.difficulty(), text,
                request.questionCount(), persistence.historical(request.skillId(), request.resumeId()),
                request.customCategories(), request.jdText());
        if (generated.isEmpty()) throw new BusinessException(ErrorCode.INTERVIEW_QUESTION_GENERATION_FAILED);
        return dto(persistence.create(request, text, generated));
    }

    /** 题库入口复用文字面试，保存已抽出的题面，不经过AI生成或简历幂等逻辑。 */
    public InterviewSessionDTO createSessionFromQuestions(List<InterviewQuestionDTO> questions,String provider,
            String skillId,String difficulty,Long knowledgeBaseId,String category) {
        registry.validate(provider);
        if(questions==null || questions.isEmpty()) throw new BusinessException(ErrorCode.INTERVIEW_QUESTION_NOT_FOUND);
        return dto(persistence.createFromQuestions(questions,skillId,difficulty,knowledgeBaseId,category,provider));
    }

    /** 查询会话并合并已持久化的草稿与评分。 */
    public InterviewSessionDTO getSession(String id) { return dto(persistence.require(id)); }

    /** 恢复某简历最近的未完成会话。 */
    public InterviewSessionDTO unfinished(Long resumeId) {
        return dto(persistence.findUnfinished(resumeId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND)));
    }

    /** 读取当前题目，第一次读取时将会话标记为进行中。 */
    public Map<String, Object> currentQuestion(String id) {
        var e = persistence.require(id);
        if (!persistence.isOpen(e) || e.getCurrentQuestionIndex() >= e.getTotalQuestions())
            return Map.of("completed", true, "message", "所有问题已回答完毕");
        persistence.start(id);
        return Map.of("completed", false, "question", persistence.questionsWithAnswers(e).get(e.getCurrentQuestionIndex()));
    }

    /** 提交后返回下一题，最后一题提交成功后在事务外入队。 */
    public SubmitAnswerResponse submit(String id, AnswerRequest request) {
        if (persistence.writeAnswer(id, request, true)) producer.sendEvaluateTask(id);
        var e = persistence.require(id);
        var list = persistence.questionsWithAnswers(e);
        boolean next = persistence.isOpen(e) && e.getCurrentQuestionIndex() < list.size();
        return new SubmitAnswerResponse(next, next ? list.get(e.getCurrentQuestionIndex()) : null,
                e.getCurrentQuestionIndex(), e.getTotalQuestions());
    }

    /** 暂存答案时不推进当前题号。 */
    public void saveAnswer(String id, AnswerRequest request) { persistence.writeAnswer(id, request, false); }

    /** 提前交卷保留未答题，后台评估时按未作答计分。 */
    public void complete(String id) { if (persistence.complete(id)) producer.sendEvaluateTask(id); }

    /** 获取已保存的评估报告，GET 不重新调用模型。 */
    public InterviewReportDTO report(String id) {
        var e = persistence.require(id);
        if (persistence.isOpen(e)) throw new BusinessException(ErrorCode.INTERVIEW_NOT_COMPLETED);
        return persistence.report(e);
    }

    /** 组装与原前端一致的会话结构。 */
    private InterviewSessionDTO dto(InterviewSessionEntity e) {
        return new InterviewSessionDTO(e.getSessionId(), e.getResumeText(), e.getTotalQuestions(),
                e.getCurrentQuestionIndex(), persistence.questionsWithAnswers(e), e.getStatus(), e.getKnowledgeBaseId(), e.getInterviewCategory());
    }
}
