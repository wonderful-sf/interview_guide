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
import java.util.function.Supplier;

/** 会话编排：出题在事务外，交卷事务提交后再发布评估任务。 */
@Service
@RequiredArgsConstructor
public class InterviewSessionService {
    private final InterviewQuestionService questions;
    private final InterviewPersistenceService persistence;
    private final ResumePersistenceService resumes;
    private final InterviewSessionCache cache;
    private final EvaluateStreamProducer producer;

    /** 根据幂等键或简历锁创建会话，刷新重试复用持久化结果。 */
    public InterviewSessionDTO createSession(Long accountId, CreateInterviewRequest request) {
        String identity = request.requestId() != null ? "request:" + request.requestId()
                : request.resumeId() != null ? "resume:" + request.resumeId() : UUID.randomUUID().toString();
        return cache.withCreationLock(identity, () -> {
            if (request.requestId() != null && request.resumeId() != null && !Boolean.TRUE.equals(request.forceCreate()))
                return cache.withCreationLock("resume:" + request.resumeId(), () -> createOrReuse(accountId, request));
            return createOrReuse(accountId, request);
        });
    }

    /** 对助手请求先在创建锁内检查幂等，再准备 JD 和出题。 */
    public CreatedSession createAssistantSession(Long accountId, String requestId, Supplier<CreateInterviewRequest> prepare) {
        String identity = requestId == null ? UUID.randomUUID().toString() : "request:" + requestId;
        return cache.withCreationLock(identity, () -> {
            var prior = findReplay(accountId, requestId, true);
            if (prior.isEmpty()) return createInternal(accountId, prepare.get());
            var session = prior.get();
            String filename = session.getResumeId() == null ? null : resumes.findById(session.getResumeId())
                    .map(resume -> resume.getOriginalFilename()).orElse(null);
            return new CreatedSession(session, filename);
        });
    }

    /** 按创建入口检查旧会话归属；新会话一律写入账号，重放时也必须属于当前账号。 */
    private Optional<InterviewSessionEntity> findReplay(Long accountId, String requestId, boolean accountScoped) {
        var prior = persistence.findByRequestId(requestId);
        if (prior.isPresent()) {
            if ("ADAPTIVE".equals(prior.get().getMode()))
                throw new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
            boolean ownedByCaller = Objects.equals(prior.get().getAccountId(), accountId);
            if (accountScoped) {
                if (!ownedByCaller) throw new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
            } else if (prior.get().getAccountId() != null) {
                // 已绑定账号的历史会话只允许原账号重放，不能再当作通用练习。
                if (!ownedByCaller) throw new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
            } else {
                persistence.requireAccessible(prior.get().getSessionId(), accountId);
            }
        }
        return prior;
    }

    /** 公共创建入口复用历史会话并附上题面。 */
    private InterviewSessionDTO createOrReuse(Long accountId, CreateInterviewRequest request) {
        return dto(findReplay(accountId, request.requestId(), request.accountScoped())
                .orElseGet(() -> createInternal(accountId, request).session()));
    }

    /** 从已授权的简历行读取正文和文件名，再创建会话。 */
    private CreatedSession createInternal(Long accountId, CreateInterviewRequest request) {
        String text = request.resumeText() == null ? "" : request.resumeText();
        String filename = null;
        if (request.resumeId() != null) {
            var resume = resumes.requireOwned(accountId, request.resumeId());
            text = resume.getResumeText() == null ? "" : resume.getResumeText();
            filename = resume.getOriginalFilename();
            if (!Boolean.TRUE.equals(request.forceCreate())) {
                var unfinished = persistence.findUnfinished(request.resumeId());
                if (unfinished.isPresent()) return new CreatedSession(unfinished.get(), filename);
            }
        }
        if (request.difficulty() != null && !Set.of("junior", "mid", "senior").contains(request.difficulty()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "面试难度不正确");
        var generated = questions.generateQuestionsBySkill(request.skillId(), request.difficulty(), text,
                request.questionCount(), persistence.historical(accountId, request.skillId(), request.resumeId()),
                request.customCategories(), request.jdText());
        if (generated.isEmpty()) throw new BusinessException(ErrorCode.INTERVIEW_QUESTION_GENERATION_FAILED);
        return new CreatedSession(persistence.create(accountId, request, text, generated), filename);
    }

    public record CreatedSession(InterviewSessionEntity session, String filename) {}

    /** 题库入口复用文字面试，保存已抽出的题面，不经过AI生成或简历幂等逻辑；登录账号写入会话归属。 */
    public InterviewSessionDTO createSessionFromQuestions(List<InterviewQuestionDTO> questions,
            String skillId,String difficulty,Long knowledgeBaseId,String category,Long accountId) {
        if(questions==null || questions.isEmpty()) throw new BusinessException(ErrorCode.INTERVIEW_QUESTION_NOT_FOUND);
        return dto(persistence.createFromQuestions(questions,skillId,difficulty,knowledgeBaseId,category,accountId));
    }

    /** 查询会话并合并已持久化的草稿与评分。 */
    public InterviewSessionDTO getSession(String id) { return dto(persistence.require(id)); }

    /** 恢复某简历最近的未完成会话。 */
    public InterviewSessionDTO unfinished(Long accountId, Long resumeId) {
        resumes.requireOwned(accountId, resumeId);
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
                e.getCurrentQuestionIndex(), persistence.questionsWithAnswers(e), e.getStatus(), e.getKnowledgeBaseId(), e.getInterviewCategory(), e.getMode());
    }
}
