package com.scnu.interview_guide.modules.interview.listener;

import com.scnu.interview_guide.common.async.AbstractStreamConsumer;
import com.scnu.interview_guide.common.constant.AsyncTaskStreamConstants;
import com.scnu.interview_guide.infrastructure.redis.RedisService;
import com.scnu.interview_guide.modules.interview.dto.InterviewReportDTO;
import com.scnu.interview_guide.modules.interview.service.*;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.util.*;

/** 共用消费模板，评估只负责本模块的领取、计算和事务保存。 */
@Component
public class EvaluateStreamConsumer extends AbstractStreamConsumer<EvaluateStreamConsumer.Payload> {
    private final InterviewPersistenceService persistence;
    private final AnswerEvaluationService evaluation;
    private final EvaluateStreamProducer producer;
    private final InterviewEvaluationProperties properties;
    static final class Payload {
        final String id;
        final String attempt = UUID.randomUUID().toString();
        InterviewReportDTO report;
        Payload(String id) { this.id = id; }
    }
    public EvaluateStreamConsumer(RedisService redis, InterviewPersistenceService persistence,
            AnswerEvaluationService evaluation, EvaluateStreamProducer producer, InterviewEvaluationProperties properties) {
        super(redis); this.persistence = persistence; this.evaluation = evaluation;
        this.producer = producer; this.properties = properties;
    }
    @Override protected boolean isEnabled() { return properties.isEnabled(); }
    @Override protected String taskDisplayName() { return "面试评估"; }
    @Override protected String streamKey() { return AsyncTaskStreamConstants.INTERVIEW_EVALUATE_STREAM_KEY; }
    @Override protected String groupName() { return AsyncTaskStreamConstants.INTERVIEW_EVALUATE_GROUP_NAME; }
    @Override protected String consumerPrefix() { return AsyncTaskStreamConstants.INTERVIEW_EVALUATE_CONSUMER_PREFIX; }
    @Override protected String threadName() { return "evaluate-consumer"; }
    @Override protected Duration pendingTimeout() { return properties.getProcessingTimeout(); }
    @Override protected Payload parsePayload(Map<String, String> data) {
        String id = data.get(AsyncTaskStreamConstants.FIELD_SESSION_ID);
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,36}")) throw new IllegalArgumentException("无效会话编号");
        return new Payload(id);
    }
    @Override protected String payloadIdentifier(Payload p) { return "sessionId=" + p.id; }
    @Override protected boolean shouldSkip(Payload p) {
        return persistence.find(p.id).map(e -> "COMPLETED".equals(e.getEvaluateStatus())).orElse(true);
    }
    @Override protected boolean tryMarkProcessing(Payload p) { return persistence.claim(p.id, p.attempt); }
    /** 数据库读取后调用模型，整个等待过程不持有业务事务。 */
    @Override protected void processBusiness(Payload p) {
        var e = persistence.find(p.id).orElse(null);
        if (e != null) p.report = evaluation.evaluateInterview(p.id, e.getResumeText(),
                persistence.questionsWithAnswers(e), e.getSkillId(),e.getLlmProvider());
    }
    @Override protected void markCompleted(Payload p) {
        if (p.report != null) persistence.saveReport(p.id, p.attempt, p.report);
    }
    @Override protected void markFailed(Payload p) { persistence.fail(p.id, p.attempt, false); }
    @Override protected void retryMessage(Payload p, int retry) {
        if (persistence.fail(p.id, p.attempt, true)) producer.sendEvaluateTask(p.id, retry);
    }
    @Override protected boolean renewTask(Payload p) { return persistence.renew(p.id, p.attempt); }
}
