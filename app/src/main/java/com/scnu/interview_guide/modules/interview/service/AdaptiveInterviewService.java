package com.scnu.interview_guide.modules.interview.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.modules.interview.dto.*;
import com.scnu.interview_guide.modules.interview.entity.InterviewSessionEntity;
import com.scnu.interview_guide.modules.interview.mapper.InterviewSessionMapper;
import com.scnu.interview_guide.modules.resume.service.ResumePersistenceService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** 外部模型操作在事务外，最终快照使用单次条件 UPDATE 原子提交。 */
@Service
@RequiredArgsConstructor
public class AdaptiveInterviewService {
    private static final String PATH = "/internal/v1/ai/interviewer";
    private final PythonAiClient ai;
    private final InterviewSessionMapper sessions;
    private final ResumePersistenceService resumes;
    private final ObjectMapper json;

    /** 先保存账号归属与创建参数；同一请求键可恢复未完成的创建。 */
    public Flux<ServerSentEvent<String>> create(Long accountId, AdaptiveInterviewRequest input) {
        InterviewSessionEntity row = null;
        if (input.requestId() != null) {
            row = sessions.selectOne(new LambdaQueryWrapper<InterviewSessionEntity>()
                    .eq(InterviewSessionEntity::getRequestId, input.requestId()));
            if (row != null && (!Objects.equals(row.getAccountId(), accountId) || !"ADAPTIVE".equals(row.getMode())
                    || "DELETING".equals(row.getAdaptiveTurnStatus())))
                throw new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
        }
        String text = Objects.requireNonNullElse(input.resumeText(), "");
        if (input.resumeId() != null) text = Objects.requireNonNullElse(resumes.requireOwned(accountId, input.resumeId()).getResumeText(), "");
        if (row == null) {
            row = new InterviewSessionEntity();
            row.setAccountId(accountId); row.setResumeId(input.resumeId()); row.setResumeText(text);
            row.setSkillId(input.skillId()); row.setDifficulty(input.difficulty());
            row.setSourceType(input.resumeId() == null ? "GENERAL" : "RESUME");
            row.setSessionId(UUID.randomUUID().toString().replace("-", "").substring(0, 16)); row.setRequestId(input.requestId());
            row.setMode("ADAPTIVE"); row.setAdaptiveTurn(0); row.setAdaptiveTurnStatus("IDLE");
            row.setStatus("CREATED"); row.setTotalQuestions(0); row.setCurrentQuestionIndex(0);
            row.setQuestionsJson("[]"); row.setEvaluateRecoveryCount(0); row.setCreatedAt(LocalDateTime.now());
            row.setAdaptiveStateJson(write(Map.of("jobDescription", Objects.requireNonNullElse(input.jobDescription(), input.skillId()))));
            if (sessions.insert(row) != 1) throw failure("保存面试会话失败");
        }
        Map<String,Object> body = creationBody(row);
        return start(row, "create-" + row.getSessionId(), null, PATH + "/create", body);
    }

    /** 在订阅生命周期内用 CAS 认领；成功依赖明确 done，EOF/错误/取消均释放。 */
    public Flux<ServerSentEvent<String>> submit(Long accountId, String id, AdaptiveTurnRequest input) {
        var row = requireAdaptive(accountId, id);
        if (!input.finish() && (input.answer() == null || input.answer().isBlank()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "回答不能为空");
        if (Objects.equals(input.turnId(), row.getAdaptiveLastTurnId()) && row.getAdaptiveLastTurnResultJson() != null)
            return Flux.just(event("done", row.getAdaptiveLastTurnResultJson()));
        if ("EVALUATED".equals(row.getStatus())) throw new BusinessException(ErrorCode.BAD_REQUEST, "面试已结束");
        if (!Objects.equals(input.expectedTurn(), row.getAdaptiveTurn()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "回答轮次已变化，请刷新页面");
        Map<String,Object> body = new HashMap<>(); body.put("sessionId", id); body.put("accountId", accountId);
        body.put("expectedTurn", input.expectedTurn()); body.put("turnId", input.turnId());
        body.put("answer", Objects.requireNonNullElse(input.answer(), "")); body.put("finish", input.finish()); body.put("timeoutMs", 180000);
        return start(row, input.turnId(), input, PATH + "/turn", body);
    }

    /** 详情查询校验本人归属，并用 checkpoint 对齐 Java 重启前遗漏的最终快照。 */
    public Map<String,Object> detail(Long accountId, String id) {
        var row = requireAdaptive(accountId, id);
        tools.jackson.databind.JsonNode upstream = ai.internalRequest(HttpMethod.POST, PATH + "/detail",
                Map.of("sessionId", id, "accountId", accountId), tools.jackson.databind.JsonNode.class);
        JsonNode state = read(upstream.toString());
        boolean processing = "PROCESSING".equals(row.getAdaptiveTurnStatus());
        boolean active = processing && row.getEvaluateUpdatedAt() != null
                && row.getEvaluateUpdatedAt().isAfter(LocalDateTime.now().minusMinutes(4));
        // 已挂起或已结束的 checkpoint 才能提交；中间 evaluate 成功但下一题失败仍需原 turnId 重试。
        boolean checkpointCompleted = "COMPLETED".equals(state.path("status").asText());
        boolean checkpointHasQuestion = !state.path("question").asText().isBlank();
        boolean behind = processing || state.path("turn").asInt() > Objects.requireNonNullElse(row.getAdaptiveTurn(), 0)
                || (checkpointCompleted && !"EVALUATED".equals(row.getStatus()))
                || ("CREATED".equals(row.getStatus()) && checkpointHasQuestion);
        boolean reconcilable = processing || "IDLE".equals(row.getAdaptiveTurnStatus());
        if (behind && reconcilable
                && (!active || Objects.equals(state.path("lastTurnId").asText(), row.getAdaptiveClaimedTurnId()))
                && (state.path("waitingForAnswer").asBoolean() || "COMPLETED".equals(state.path("status").asText()))) {
            var update = owned(row).eq(InterviewSessionEntity::getAdaptiveTurn, row.getAdaptiveTurn());
            if (processing) {
                update.eq(InterviewSessionEntity::getAdaptiveTurnStatus, "PROCESSING");
                if (active) update.eq(InterviewSessionEntity::getAdaptiveClaimedTurnId, row.getAdaptiveClaimedTurnId());
                else update.lt(InterviewSessionEntity::getEvaluateUpdatedAt, LocalDateTime.now().minusMinutes(4));
            } else if ("IDLE".equals(row.getAdaptiveTurnStatus())) {
                update.eq(InterviewSessionEntity::getAdaptiveTurnStatus, "IDLE");
            }
            applySnapshot(update, row, state); sessions.update(null, update);
            active = false;
        }
        Map<String, Object> result = json.convertValue(state, new TypeReference<>() {});
        result.put("processing", active); return result;
    }

    /** 提前结束保留已答内容，在同一 graph 内生成报告。 */
    public Flux<ServerSentEvent<String>> finish(Long accountId, String id, AdaptiveTurnRequest input) {
        return submit(accountId, id, new AdaptiveTurnRequest(input.expectedTurn(), input.turnId(), "", true));
    }

    /** 清除当前账号的动态会话、Python 检查点及其派生记忆。 */
    public void delete(Long accountId, String id) {
        var row = sessions.selectOne(new LambdaQueryWrapper<InterviewSessionEntity>()
                .eq(InterviewSessionEntity::getSessionId, id).eq(InterviewSessionEntity::getAccountId, accountId)
                .eq(InterviewSessionEntity::getMode, "ADAPTIVE"));
        if (row == null) throw new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
        if (!"DELETING".equals(row.getAdaptiveTurnStatus())) {
            int claimed = sessions.update(null, owned(row).ne(InterviewSessionEntity::getAdaptiveTurnStatus, "DELETING")
                    .set(InterviewSessionEntity::getAdaptiveTurnStatus, "DELETING"));
            if (claimed != 1) {
                row = sessions.selectOne(new LambdaQueryWrapper<InterviewSessionEntity>()
                        .eq(InterviewSessionEntity::getSessionId, id).eq(InterviewSessionEntity::getAccountId, accountId)
                        .eq(InterviewSessionEntity::getMode, "ADAPTIVE"));
                if (row == null || !"DELETING".equals(row.getAdaptiveTurnStatus()))
                    throw new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
            }
        }
        ai.internalRequest(HttpMethod.DELETE, PATH + "/delete",
                Map.of("sessionId", id, "accountId", accountId), Void.class);
        if (sessions.deleteById(row.getId()) != 1)
            throw new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
    }

    private Flux<ServerSentEvent<String>> start(InterviewSessionEntity row, String claim, AdaptiveTurnRequest turn, String path, Map<String,Object> body) {
        return Flux.defer(() -> {
            var condition = owned(row).eq(InterviewSessionEntity::getAdaptiveTurn, row.getAdaptiveTurn())
                    .and(q -> q.eq(InterviewSessionEntity::getAdaptiveTurnStatus, "IDLE")
                            .or(stale -> stale.eq(InterviewSessionEntity::getAdaptiveTurnStatus, "PROCESSING")
                                    .lt(InterviewSessionEntity::getEvaluateUpdatedAt, LocalDateTime.now().minusMinutes(4))))
                    .set(InterviewSessionEntity::getAdaptiveTurnStatus, "PROCESSING")
                    .set(InterviewSessionEntity::getAdaptiveClaimedTurnId, claim)
                    .set(InterviewSessionEntity::getEvaluateUpdatedAt, LocalDateTime.now());
            if (sessions.update(null, condition) != 1) throw new BusinessException(ErrorCode.BAD_REQUEST, "回答正在处理，请稍候刷新");
            AtomicBoolean confirmed = new AtomicBoolean();
            return Flux.defer(() -> ai.internalStream(path, body)).publishOn(Schedulers.boundedElastic()).map(frame -> {
                JsonNode data = read(frame.data() == null ? "{}" : frame.data().toString());
                if ("error".equals(frame.event())) throw failure("动态面试处理失败，请重试原回答");
                if ("done".equals(frame.event())) {
                    if (!row.getSessionId().equals(data.path("sessionId").asText()) ||
                            !(data.path("waitingForAnswer").asBoolean() || "COMPLETED".equals(data.path("status").asText())))
                        throw failure("动态面试完成状态无效");
                    if (turn != null && (!claim.equals(data.path("lastTurnId").asText())
                            || data.path("turn").asInt() != turn.expectedTurn() + (turn.finish() ? 0 : 1)))
                        throw failure("动态面试轮次无效");
                    var update = owned(row).eq(InterviewSessionEntity::getAdaptiveTurnStatus, "PROCESSING")
                            .eq(InterviewSessionEntity::getAdaptiveClaimedTurnId, claim)
                            .eq(InterviewSessionEntity::getAdaptiveTurn, row.getAdaptiveTurn());
                    applySnapshot(update, row, data);
                    if (sessions.update(null, update) != 1) throw failure("面试状态已变化，请刷新页面");
                    confirmed.set(true);
                }
                return event(frame.event(), data.toString());
            }).concatWith(Flux.defer(() -> confirmed.get() ? Flux.empty() : Flux.error(failure("面试连接中断，请重试原回答"))))
                    .doFinally(signal -> {
                        if (!confirmed.get()) sessions.update(null, owned(row)
                                .eq(InterviewSessionEntity::getAdaptiveTurnStatus, "PROCESSING")
                                .eq(InterviewSessionEntity::getAdaptiveClaimedTurnId, claim)
                                .set(InterviewSessionEntity::getAdaptiveTurnStatus, "IDLE")
                                .set(InterviewSessionEntity::getAdaptiveClaimedTurnId, null));
                    }).onErrorResume(error -> Flux.just(event("error", "{\"message\":\"动态面试处理失败，请重试原回答\"}")));
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private void applySnapshot(LambdaUpdateWrapper<InterviewSessionEntity> update, InterviewSessionEntity row, JsonNode state) {
        var questions = new ArrayList<InterviewQuestionDTO>();
        int index = 0;
        for (JsonNode item : state.path("history")) {
            questions.add(InterviewQuestionDTO.create(index++, item.path("question").asText(), "ADAPTIVE", item.path("topic").asText())
                    .withAnswer(item.path("answer").asText()).withEvaluation(item.path("score").asInt(), item.path("feedback").asText()));
        }
        if (!"COMPLETED".equals(state.path("status").asText()))
            questions.add(InterviewQuestionDTO.create(index, state.path("question").asText(), "ADAPTIVE", state.path("focus").asText()));
        update.set(InterviewSessionEntity::getAdaptiveStateJson, state.toString())
                .set(InterviewSessionEntity::getAdaptiveTurn, state.path("turn").asInt())
                .set(InterviewSessionEntity::getAdaptiveLastTurnId, state.path("lastTurnId").asText())
                .set(InterviewSessionEntity::getAdaptiveLastTurnResultJson, state.toString())
                .set(InterviewSessionEntity::getAdaptiveTurnStatus, "IDLE").set(InterviewSessionEntity::getAdaptiveClaimedTurnId, null)
                .set(InterviewSessionEntity::getQuestionsJson, write(questions)).set(InterviewSessionEntity::getTotalQuestions, questions.size())
                .set(InterviewSessionEntity::getCurrentQuestionIndex, state.path("turn").asInt())
                .set(InterviewSessionEntity::getStatus, "COMPLETED".equals(state.path("status").asText()) ? "EVALUATED" : "IN_PROGRESS");
        JsonNode report = state.path("report");
        if (!report.isMissingNode() && !report.isNull() && "COMPLETED".equals(state.path("status").asText())) {
            var compatible = json.createObjectNode();
            for (String field : List.of("sessionId", "totalQuestions", "overallScore", "categoryScores", "questionDetails", "overallFeedback", "strengths", "improvements", "referenceAnswers"))
                compatible.set(field, report.path(field));
            update.set(InterviewSessionEntity::getAdaptiveReportJson, report.toString())
                    .set(InterviewSessionEntity::getReportJson, compatible.toString()).set(InterviewSessionEntity::getOverallScore, report.path("overallScore").asInt())
                    .set(InterviewSessionEntity::getEvaluateStatus, "COMPLETED");
            if (row.getCompletedAt() == null) update.set(InterviewSessionEntity::getCompletedAt, LocalDateTime.now());
        }
    }

    private InterviewSessionEntity requireAdaptive(Long accountId, String id) {
        var row = sessions.selectOne(new LambdaQueryWrapper<InterviewSessionEntity>().eq(InterviewSessionEntity::getSessionId, id)
                .eq(InterviewSessionEntity::getAccountId, accountId).eq(InterviewSessionEntity::getMode, "ADAPTIVE"));
        if (row == null || "DELETING".equals(row.getAdaptiveTurnStatus()))
            throw new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
        return row;
    }
    private LambdaUpdateWrapper<InterviewSessionEntity> owned(InterviewSessionEntity row) {
        return new LambdaUpdateWrapper<InterviewSessionEntity>().eq(InterviewSessionEntity::getSessionId, row.getSessionId())
                .eq(InterviewSessionEntity::getAccountId, row.getAccountId()).eq(InterviewSessionEntity::getMode, "ADAPTIVE");
    }
    private Map<String,Object> creationBody(InterviewSessionEntity row) {
        JsonNode state = read(Objects.requireNonNullElse(row.getAdaptiveStateJson(), "{}"));
        return Map.of("sessionId", row.getSessionId(), "accountId", row.getAccountId(), "resumeText", row.getResumeText(),
                "jobDescription", state.path("jobDescription").asText(row.getSkillId()), "timeoutMs", 180000);
    }
    private BusinessException failure(String message) { return new BusinessException(ErrorCode.INTERNAL_ERROR, message); }
    private ServerSentEvent<String> event(String name, String data) { return ServerSentEvent.<String>builder(data).event(name).build(); }
    private JsonNode read(String value) { try { return json.readTree(value); } catch (Exception error) { throw failure("读取面试状态失败"); } }
    private String write(Object value) { try { return json.writeValueAsString(value); } catch (Exception error) { throw failure("保存面试状态失败"); } }
}

