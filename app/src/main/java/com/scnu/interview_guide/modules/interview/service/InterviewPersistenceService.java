package com.scnu.interview_guide.modules.interview.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scnu.interview_guide.common.exception.*;
import com.scnu.interview_guide.infrastructure.redis.InterviewSessionCache;
import com.scnu.interview_guide.modules.auth.config.AuthProperties;
import com.scnu.interview_guide.modules.interview.dto.*;
import com.scnu.interview_guide.modules.interview.entity.*;
import com.scnu.interview_guide.modules.interview.mapper.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.*;

/** 文字面试的数据库事务边界，耗时模型调用由外层服务执行。 */
@Service
@RequiredArgsConstructor
public class InterviewPersistenceService {
    private final InterviewSessionMapper sessions;
    private final InterviewAnswerMapper answers;
    private final ObjectMapper mapper;
    private final InterviewSessionCache cache;
    private final AuthProperties auth;

    /** 按业务会话编号查询，不存在则返回业务错误。 */
    public InterviewSessionEntity require(String id) {
        return find(id).orElseThrow(() -> new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND));
    }

    /** 查询会话，可用于判断重复消息与删除。 */
    public Optional<InterviewSessionEntity> find(String id) {
        return Optional.ofNullable(sessions.selectOne(new LambdaQueryWrapper<InterviewSessionEntity>()
                .eq(InterviewSessionEntity::getSessionId, id)));
    }

    /** 从持久化的幂等键恢复创建结果。 */
    public Optional<InterviewSessionEntity> findByRequestId(String requestId) {
        if (requestId == null) return Optional.empty();
        return Optional.ofNullable(sessions.selectOne(new LambdaQueryWrapper<InterviewSessionEntity>()
                .eq(InterviewSessionEntity::getRequestId, requestId)));
    }

    /** 找到同一简历最近尚未结束的会话。 */
    public Optional<InterviewSessionEntity> findUnfinished(Long resumeId) {
        return Optional.ofNullable(sessions.selectOne(new LambdaQueryWrapper<InterviewSessionEntity>()
                .eq(InterviewSessionEntity::getResumeId, resumeId)
                .in(InterviewSessionEntity::getStatus, "CREATED", "IN_PROGRESS")
                .and(mode -> mode.isNull(InterviewSessionEntity::getMode)
                        .or().ne(InterviewSessionEntity::getMode, "ADAPTIVE"))
                .and(turn -> turn.isNull(InterviewSessionEntity::getAdaptiveTurnStatus)
                        .or().ne(InterviewSessionEntity::getAdaptiveTurnStatus, "DELETING"))
                .orderByDesc(InterviewSessionEntity::getCreatedAt).last("LIMIT 1")));
    }

    /** 最新会话排在前面；指定简历时只取该简历的记录。 */
    public List<InterviewSessionEntity> list(Long resumeId) {
        return sessions.selectList(new LambdaQueryWrapper<InterviewSessionEntity>()
                .eq(resumeId != null, InterviewSessionEntity::getResumeId, resumeId)
                .orderByDesc(InterviewSessionEntity::getCreatedAt));
    }

    /** 按账号访问个人面试，启用共享工作台时兼容旧会话。 */
    public void requireAccessible(String id, Long accountId) {
        var scope = auth.isSharedWorkspaceEnabled() ? visibleTo(accountId)
                : new LambdaQueryWrapper<InterviewSessionEntity>().eq(InterviewSessionEntity::getAccountId, accountId);
        if (!sessions.exists(scope.eq(InterviewSessionEntity::getSessionId, id))) {
            throw new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
        }
    }

    /** 按账号读取面试；仅共享工作台允许兼容可见的旧会话。 */
    public List<InterviewSessionEntity> listVisibleTo(Long accountId) {
        var scope = auth.isSharedWorkspaceEnabled() ? visibleTo(accountId)
                : new LambdaQueryWrapper<InterviewSessionEntity>().eq(InterviewSessionEntity::getAccountId, accountId);
        return sessions.selectList(scope.orderByDesc(InterviewSessionEntity::getCreatedAt));
    }

    private LambdaQueryWrapper<InterviewSessionEntity> visibleTo(Long accountId) {
        return new LambdaQueryWrapper<InterviewSessionEntity>().and(query -> query
                .eq(InterviewSessionEntity::getAccountId, accountId)
                .or(legacy -> legacy.isNull(InterviewSessionEntity::getAccountId).and(resume -> resume
                        .isNull(InterviewSessionEntity::getResumeId)
                        .or().apply("resume_id IN (SELECT id FROM resumes WHERE account_id = {0})", accountId))));
    }

    /** 获取出题去重所需的历史摘要，限制最近二十个会话。 */
    public List<HistoricalQuestion> historical(Long accountId, String skillId, Long resumeId) {
        var query = visibleTo(accountId).eq(InterviewSessionEntity::getSkillId, skillId);
        if (resumeId == null) query.isNull(InterviewSessionEntity::getResumeId);
        else query.eq(InterviewSessionEntity::getResumeId, resumeId);
        var previous = sessions.selectList(query.orderByDesc(InterviewSessionEntity::getCreatedAt).last("LIMIT 20"));
        return previous.stream().flatMap(e -> baseQuestions(e).stream()).filter(q -> !q.isFollowUp())
                .map(q -> new HistoricalQuestion(q.question(), q.type(), q.topicSummary())).limit(100).toList();
    }

    /** 出题成功后短事务保存会话，不把模型请求放入事务；登录账号始终写入归属，避免产生越权可见的无主会话。 */
    @Transactional
    public InterviewSessionEntity create(Long accountId, CreateInterviewRequest request, String resumeText,
                                         List<InterviewQuestionDTO> questions) {
        return insertSession(request, resumeText, questions, null, null, accountId);
    }

    /** 保存知识库抽题结果及来源，不依赖原题记录，删除或重建题库不影响面试。 */
    @Transactional
    public InterviewSessionEntity createFromQuestions(List<InterviewQuestionDTO> questions,String skillId,
            String difficulty,Long knowledgeBaseId,String category,Long accountId) {
        var request=new CreateInterviewRequest("",questions.size(),null,null,skillId,difficulty,null,null,null);
        return insertSession(request,"",questions,knowledgeBaseId,category,accountId);
    }

    /** 两种创建入口共用持久化字段和题面快照，调用方负责事务。 */
    private InterviewSessionEntity insertSession(CreateInterviewRequest request,String resumeText,List<InterviewQuestionDTO> questions,
            Long knowledgeBaseId,String category,Long accountId) {
        InterviewSessionEntity e = new InterviewSessionEntity();
        e.setAccountId(accountId);
        e.setKnowledgeBaseId(knowledgeBaseId); e.setInterviewCategory(category);
        e.setSourceType(knowledgeBaseId!=null ? "KNOWLEDGE_BASE" : request.resumeId()==null ? "GENERAL" : "RESUME");
        e.setSessionId(UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        e.setRequestId(request.requestId()); e.setResumeId(request.resumeId()); e.setResumeText(resumeText);
        e.setSkillId(request.skillId()); e.setDifficulty(request.difficulty() == null ? "mid" : request.difficulty());
        e.setTotalQuestions(questions.size()); e.setCurrentQuestionIndex(0); e.setQuestionsJson(json(questions));
        e.setStatus("CREATED"); e.setEvaluateRecoveryCount(0); e.setCreatedAt(LocalDateTime.now());
        if (sessions.insert(e) != 1) throw new BusinessException(ErrorCode.INTERNAL_ERROR, "保存面试会话失败");
        return e;
    }

    /** 读取不可变题面；调用方先查数据库，删除后的缓存不会恢复出幽灵会话。 */
    public List<InterviewQuestionDTO> baseQuestions(InterviewSessionEntity e) {
        return cache.questions(e.getSessionId(), e.getQuestionsJson());
    }

    /** 答案按题号升序排列。 */
    public List<InterviewAnswerEntity> findAnswers(String id) {
        return answers.selectList(new LambdaQueryWrapper<InterviewAnswerEntity>()
                .eq(InterviewAnswerEntity::getSessionId, id).orderByAsc(InterviewAnswerEntity::getQuestionIndex));
    }

    /** 将数据库答案覆盖到题面，重启或缓存丢失后也能恢复草稿。 */
    public List<InterviewQuestionDTO> questionsWithAnswers(InterviewSessionEntity e) {
        var byIndex = new HashMap<Integer, InterviewAnswerEntity>();
        findAnswers(e.getSessionId()).forEach(a -> byIndex.put(a.getQuestionIndex(), a));
        return baseQuestions(e).stream().map(q -> {
            var a = byIndex.get(q.questionIndex());
            if (a == null) return q;
            var result = q.withAnswer(a.getUserAnswer());
            return a.getScore() == null ? result : result.withEvaluation(a.getScore(), a.getFeedback());
        }).toList();
    }

    /** 首次读取题目时启动面试；不会覆盖已交卷状态。 */
    @Transactional
    public void start(String id) {
        ensureLegacyMode(require(id));
        sessions.update(null, new LambdaUpdateWrapper<InterviewSessionEntity>()
                .eq(InterviewSessionEntity::getSessionId, id).eq(InterviewSessionEntity::getStatus, "CREATED")
                .set(InterviewSessionEntity::getStatus, "IN_PROGRESS"));
    }

    /** 行锁串行化同一会话的答题/交卷，答案与进度在同一事务提交。 */
    @Transactional
    public boolean writeAnswer(String id, AnswerRequest request, boolean advance) {
        InterviewSessionEntity e = lock(id);
        ensureLegacyMode(e);
        ensureOpen(e);
        int index = request.questionIndex();
        if (index < 0 || index >= e.getTotalQuestions()) throw new BusinessException(ErrorCode.INTERVIEW_QUESTION_NOT_FOUND);
        if (index > e.getCurrentQuestionIndex()) throw new BusinessException(ErrorCode.BAD_REQUEST, "请按顺序回答问题");
        if (advance && index < e.getCurrentQuestionIndex()) return false; // 重复提交不回退或覆盖答案。
        var a = answers.selectOne(new LambdaQueryWrapper<InterviewAnswerEntity>()
                .eq(InterviewAnswerEntity::getSessionId, id).eq(InterviewAnswerEntity::getQuestionIndex, index));
        if (a == null) {
            a = new InterviewAnswerEntity(); a.setSessionId(id); a.setQuestionIndex(index);
            a.setUserAnswer(request.answer()); a.setAnsweredAt(LocalDateTime.now()); answers.insert(a);
        } else {
            a.setUserAnswer(request.answer()); a.setAnsweredAt(LocalDateTime.now()); answers.updateById(a);
        }
        int next = advance ? index + 1 : e.getCurrentQuestionIndex();
        boolean completed = next == e.getTotalQuestions();
        var update = new LambdaUpdateWrapper<InterviewSessionEntity>().eq(InterviewSessionEntity::getId, e.getId())
                .set(InterviewSessionEntity::getCurrentQuestionIndex, next)
                .set(InterviewSessionEntity::getStatus, completed ? "COMPLETED" : "IN_PROGRESS");
        if (completed) readyEvaluation(update);
        sessions.update(null, update);
        return completed;
    }

    /** 提前交卷；已经结束时不再次投递，避免重复评估。 */
    @Transactional
    public boolean complete(String id) {
        var e = lock(id);
        ensureLegacyMode(e);
        if (!isOpen(e)) return false;
        var update = new LambdaUpdateWrapper<InterviewSessionEntity>().eq(InterviewSessionEntity::getId, e.getId())
                .set(InterviewSessionEntity::getStatus, "COMPLETED")
                .set(InterviewSessionEntity::getCurrentQuestionIndex, e.getTotalQuestions());
        readyEvaluation(update); sessions.update(null, update); return true;
    }

    /** 设置交卷时间和待评估状态，调用者负责事务。 */
    private void readyEvaluation(LambdaUpdateWrapper<InterviewSessionEntity> update) {
        update.set(InterviewSessionEntity::getCompletedAt, LocalDateTime.now())
                .set(InterviewSessionEntity::getEvaluateStatus, "PENDING")
                .set(InterviewSessionEntity::getEvaluateUpdatedAt, LocalDateTime.now());
    }

    /** 获取行锁，使进度检查和写入不可被并发交卷穿插。 */
    private InterviewSessionEntity lock(String id) {
        var e = sessions.selectOne(new LambdaQueryWrapper<InterviewSessionEntity>()
                .eq(InterviewSessionEntity::getSessionId, id).last("FOR UPDATE"));
        if (e == null) throw new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
        return e;
    }

    /** 判断会话是否还允许修改答案。 */
    public boolean isOpen(InterviewSessionEntity e) { return Set.of("CREATED", "IN_PROGRESS").contains(e.getStatus()); }

    /** 已交卷后的答案不可再修改，否则报告会与答案不一致。 */
    private void ensureOpen(InterviewSessionEntity e) {
        if (!isOpen(e)) throw new BusinessException(ErrorCode.INTERVIEW_ALREADY_COMPLETED);
    }

    /** 原子领取评估，重复消息只能有一个执行者成功。 */
    @Transactional
    public boolean claim(String id, String attempt) {
        return sessions.update(null, new LambdaUpdateWrapper<InterviewSessionEntity>()
                .eq(InterviewSessionEntity::getSessionId, id).eq(InterviewSessionEntity::getStatus, "COMPLETED")
                .eq(InterviewSessionEntity::getEvaluateStatus, "PENDING")
                .set(InterviewSessionEntity::getEvaluateStatus, "PROCESSING")
                .set(InterviewSessionEntity::getEvaluateAttemptId, attempt)
                .set(InterviewSessionEntity::getEvaluateError, null)
                .set(InterviewSessionEntity::getEvaluateUpdatedAt, LocalDateTime.now())) == 1;
    }

    /** 仅允许当前执行者刷新心跳。 */
    @Transactional
    public boolean renew(String id, String attempt) {
        return sessions.update(null, owned(id, attempt)
                .set(InterviewSessionEntity::getEvaluateUpdatedAt, LocalDateTime.now())) == 1;
    }

    /** 当前执行者在一个事务内保存整份报告、每题评价和最终状态。 */
    @Transactional
    public boolean saveReport(String id, String attempt, InterviewReportDTO report) {
        if (sessions.update(null, owned(id, attempt)
                .set(InterviewSessionEntity::getEvaluateStatus, "COMPLETED")
                .set(InterviewSessionEntity::getEvaluateAttemptId, null)
                .set(InterviewSessionEntity::getEvaluateError, null)
                .set(InterviewSessionEntity::getEvaluateUpdatedAt, LocalDateTime.now())
                .set(InterviewSessionEntity::getStatus, "EVALUATED")
                .set(InterviewSessionEntity::getOverallScore, report.overallScore())
                .set(InterviewSessionEntity::getReportJson, json(report))) != 1) return false;
        var existing = new HashMap<Integer, InterviewAnswerEntity>();
        findAnswers(id).forEach(a -> existing.put(a.getQuestionIndex(), a));
        for (var q : report.questionDetails()) {
            var a = existing.get(q.questionIndex());
            boolean insert = a == null;
            if (insert) { a = new InterviewAnswerEntity(); a.setSessionId(id); a.setQuestionIndex(q.questionIndex());
                a.setUserAnswer(q.userAnswer()); a.setAnsweredAt(LocalDateTime.now()); }
            a.setScore(q.score()); a.setFeedback(q.feedback());
            var reference = report.referenceAnswers().stream().filter(r -> r.questionIndex() == q.questionIndex()).findFirst();
            if (reference.isPresent()) { a.setReferenceAnswer(reference.get().referenceAnswer());
                a.setKeyPointsJson(json(reference.get().keyPoints())); }
            if (insert) answers.insert(a); else answers.updateById(a);
        }
        return true;
    }

    /** 失败后转为待重试或最终失败，旧执行者不能覆盖新状态。 */
    @Transactional
    public boolean fail(String id, String attempt, boolean retry) {
        return sessions.update(null, owned(id, attempt).set(InterviewSessionEntity::getEvaluateStatus, retry ? "PENDING" : "FAILED")
                .set(InterviewSessionEntity::getEvaluateAttemptId, null)
                .set(InterviewSessionEntity::getEvaluateError, retry ? null : "面试评估失败，请稍后重试")
                .set(InterviewSessionEntity::getEvaluateUpdatedAt, LocalDateTime.now())) == 1;
    }

    /** 发送失败只影响尚未被领取的任务。 */
    @Transactional
    public void enqueueFailed(String id) {
        sessions.update(null, new LambdaUpdateWrapper<InterviewSessionEntity>()
                .eq(InterviewSessionEntity::getSessionId, id).eq(InterviewSessionEntity::getEvaluateStatus, "PENDING")
                .set(InterviewSessionEntity::getEvaluateStatus, "FAILED")
                .set(InterviewSessionEntity::getEvaluateError, "评估任务投递失败，请稍后重试"));
    }

    /** 恢复失联评估；旧时间和旧状态条件用于避免重复补投。 */
    @Transactional
    public List<String> recover(LocalDateTime pendingBefore, LocalDateTime processingBefore, int max) {
        var stale = sessions.selectList(new LambdaQueryWrapper<InterviewSessionEntity>()
                .and(w -> w.eq(InterviewSessionEntity::getEvaluateStatus, "PENDING").lt(InterviewSessionEntity::getEvaluateUpdatedAt, pendingBefore))
                .or(w -> w.eq(InterviewSessionEntity::getEvaluateStatus, "PROCESSING").lt(InterviewSessionEntity::getEvaluateUpdatedAt, processingBefore))
                .orderByAsc(InterviewSessionEntity::getEvaluateUpdatedAt).last("LIMIT 10"));
        var ready = new ArrayList<String>();
        for (var e : stale) {
            boolean exhausted = e.getEvaluateRecoveryCount() >= max;
            int changed = sessions.update(null, new LambdaUpdateWrapper<InterviewSessionEntity>()
                    .eq(InterviewSessionEntity::getId, e.getId()).eq(InterviewSessionEntity::getEvaluateStatus, e.getEvaluateStatus())
                    .eq(InterviewSessionEntity::getEvaluateUpdatedAt, e.getEvaluateUpdatedAt())
                    .set(InterviewSessionEntity::getEvaluateStatus, exhausted ? "FAILED" : "PENDING")
                    .set(InterviewSessionEntity::getEvaluateAttemptId, null)
                    .set(InterviewSessionEntity::getEvaluateError, exhausted ? "自动恢复次数达到上限" : null)
                    .set(InterviewSessionEntity::getEvaluateRecoveryCount, e.getEvaluateRecoveryCount() + (exhausted ? 0 : 1))
                    .set(InterviewSessionEntity::getEvaluateUpdatedAt, LocalDateTime.now()));
            if (changed == 1 && !exhausted) ready.add(e.getSessionId());
        }
        return ready;
    }

    /** 删除会话后由数据库外键级联删除答案。 */
    @Transactional
    public void delete(String id) {
        var e = require(id);
        ensureLegacyMode(e);
        sessions.deleteById(e.getId());
    }

    /** 旧静态面试入口不得更改动态面试状态，动态会话只能通过 adaptive API 管理。 */
    private void ensureLegacyMode(InterviewSessionEntity e) {
        if ("ADAPTIVE".equals(e.getMode()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "动态面试请使用动态面试接口");
    }

    /** 统一执行权条件。 */
    private LambdaUpdateWrapper<InterviewSessionEntity> owned(String id, String attempt) {
        return new LambdaUpdateWrapper<InterviewSessionEntity>().eq(InterviewSessionEntity::getSessionId, id)
                .eq(InterviewSessionEntity::getEvaluateStatus, "PROCESSING").eq(InterviewSessionEntity::getEvaluateAttemptId, attempt);
    }

    /** 序列化持久化的列表与报告。 */
    public String json(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (Exception e) { throw new BusinessException(ErrorCode.INTERNAL_ERROR, "面试数据转换失败"); }
    }

    /** 读取已生成报告，不触发付费模型调用。 */
    public InterviewReportDTO report(InterviewSessionEntity e) {
        if (e.getReportJson() == null) throw new BusinessException(ErrorCode.INTERVIEW_REPORT_NOT_READY);
        try { return mapper.readValue(e.getReportJson(), InterviewReportDTO.class); }
        catch (Exception error) { throw new BusinessException(ErrorCode.INTERNAL_ERROR, "读取面试报告失败"); }
    }
}
