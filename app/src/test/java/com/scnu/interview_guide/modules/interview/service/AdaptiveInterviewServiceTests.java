package com.scnu.interview_guide.modules.interview.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.modules.interview.dto.AdaptiveInterviewRequest;
import com.scnu.interview_guide.modules.interview.dto.AdaptiveTurnRequest;
import com.scnu.interview_guide.modules.interview.entity.InterviewSessionEntity;
import com.scnu.interview_guide.modules.interview.mapper.InterviewSessionMapper;
import com.scnu.interview_guide.modules.resume.service.ResumePersistenceService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.http.HttpMethod;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 离线验证归属、条件更新和 SSE 确认边界，不连接日常数据库。 */
class AdaptiveInterviewServiceTests {
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final String BASE = "/internal/v1/ai/interviewer";
    private static final String SESSION = "adaptive-session";
    private static final String TURN = "turn-test-0001";
    private final PythonAiClient ai = mock(PythonAiClient.class);
    private final InterviewSessionMapper sessions = mock(InterviewSessionMapper.class);
    private final ResumePersistenceService resumes = mock(ResumePersistenceService.class);
    private final ObjectMapper json = new ObjectMapper();
    private final tools.jackson.databind.ObjectMapper wireJson = new tools.jackson.databind.ObjectMapper();
    private final List<Update> updates = new CopyOnWriteArrayList<>();
    private AdaptiveInterviewService service;
    private InterviewSessionEntity row;

    record Update(String where, Map<String,Object> params, Map<String,Object> fields) {}

    @BeforeEach void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "adaptive-unit"), InterviewSessionEntity.class);
        service = new AdaptiveInterviewService(ai, sessions, resumes, json);
        row = new InterviewSessionEntity();
        row.setId(71L);
        row.setSessionId(SESSION); row.setAccountId(7L); row.setMode("ADAPTIVE");
        row.setAdaptiveTurn(0); row.setAdaptiveTurnStatus("IDLE"); row.setStatus("IN_PROGRESS");
        row.setResumeText("合成简历"); row.setSkillId("Java"); row.setAdaptiveStateJson("{}");
        when(sessions.selectOne(any())).thenReturn(row);
        when(sessions.update(isNull(), ArgumentMatchers.<Wrapper<InterviewSessionEntity>>any())).thenAnswer(call -> {
            updates.add(capture(call.getArgument(1)));
            return 1;
        });
    }

    @Test void createCommitsOnlyAfterLegalDoneAndForwardsPrincipal() {
        when(sessions.selectOne(any())).thenReturn(null);
        when(sessions.insert(any(InterviewSessionEntity.class))).thenReturn(1);
        when(ai.internalStream(eq(BASE + "/create"), any())).thenAnswer(call -> {
            Map<?,?> body = call.getArgument(1);
            assertThat(body.get("accountId")).isEqualTo(7L);
            assertThat(body.get("resumeText")).isEqualTo("合成简历");
            return Flux.just(frame("question", Map.of("question", "首问")),
                    frame("done", waiting((String) body.get("sessionId"), 0, "")));
        });
        var stream = service.create(7L, new AdaptiveInterviewRequest("Java", "mid", null, "合成简历", "后端", "create-test-0001"));
        assertThat(updates).isEmpty();
        assertThat(names(stream)).containsExactly("question", "done");
        assertThat(updates).hasSize(2);
        assertThat(updates.getFirst().fields()).containsEntry("adaptive_turn_status", "PROCESSING");
        assertThat(updates.getLast().fields()).containsEntry("status", "IN_PROGRESS")
                .containsEntry("adaptive_turn", 0).containsEntry("adaptive_turn_status", "IDLE");
        assertClaimedCommit(updates.getLast(), "create-" + updates.getLast().params().values().stream()
                .filter(value -> value instanceof String s && s.length() == 16).findFirst().orElseThrow());
        verify(sessions, never()).updateById(any(InterviewSessionEntity.class));
    }

    @Test void deleteClearsPythonCheckpointBeforeRemovingOwnedAdaptiveRow() {
        when(sessions.deleteById(71L)).thenReturn(1);

        service.delete(7L, SESSION);

        assertThat(updates).hasSize(1);
        assertThat(updates.getFirst().fields()).containsEntry("adaptive_turn_status", "DELETING");
        verify(ai).internalRequest(HttpMethod.DELETE, BASE + "/delete",
                Map.of("sessionId", SESSION, "accountId", 7L), Void.class);
        verify(sessions).deleteById(71L);
    }

    @Test void deleteDoesNotTouchPythonWhenSessionIsNotOwned() {
        when(sessions.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.delete(8L, SESSION))
                .isInstanceOf(com.scnu.interview_guide.common.exception.BusinessException.class);

        verifyNoInteractions(ai);
        verify(sessions, never()).deleteById(anyLong());
    }

    @Test void createReplayCannotClaimADeletingSession() {
        var stream = service.create(7L, new AdaptiveInterviewRequest(
                "Java", "mid", null, "合成简历", "后端", "create-replay-test-0001"));
        row.setAdaptiveTurnStatus("DELETING");
        doAnswer(call -> {
            updates.add(capture(call.getArgument(1)));
            return "DELETING".equals(row.getAdaptiveTurnStatus()) ? 0 : 1;
        }).when(sessions).update(isNull(), ArgumentMatchers.<Wrapper<InterviewSessionEntity>>any());

        assertThatThrownBy(() -> stream.collectList().block(TIMEOUT))
                .isInstanceOf(com.scnu.interview_guide.common.exception.BusinessException.class);

        assertThat(updates).hasSize(1);
        assertThat(updates.getFirst().where()).contains("adaptive_turn_status");
        assertThat(updates.getFirst().params().values()).contains("IDLE", "PROCESSING");
        verifyNoInteractions(ai);
    }

    @Test void eofWithoutDoneDoesNotCommitAndReleasesTheClaim() {
        when(ai.internalStream(eq(BASE + "/turn"), any())).thenReturn(Flux.just(
                frame("question", Map.of("question", "尚未确认"))));
        assertThat(names(service.submit(7L, SESSION, turn(0, TURN)))).containsExactly("question", "error");
        awaitRelease();
        assertThat(updates).noneSatisfy(update -> assertThat(update.fields()).containsKey("adaptive_state_json"));
        assertThat(updates.getLast().fields()).containsEntry("adaptive_turn_status", "IDLE")
                .containsEntry("adaptive_claimed_turn_id", null);
        assertThat(updates.getLast().params().values()).contains(SESSION, 7L, TURN, "PROCESSING");
    }

    @Test void asynchronousQuestionAndReportKeepClaimUntilDoneAndNeverUpdateAnEntity() throws Exception {
        var upstream = Sinks.many().unicast().<ServerSentEvent<JsonNode>>onBackpressureBuffer();
        var subscribed = new CountDownLatch(1);
        var relayed = new CountDownLatch(2);
        var claims = new AtomicInteger();
        doAnswer(call -> {
            Update update = capture(call.getArgument(1)); updates.add(update);
            if ("PROCESSING".equals(update.fields().get("adaptive_turn_status")))
                return claims.incrementAndGet() == 1 ? 1 : 0;
            return 1;
        }).when(sessions).update(isNull(), ArgumentMatchers.<Wrapper<InterviewSessionEntity>>any());
        when(ai.internalStream(eq(BASE + "/turn"), any())).thenReturn(
                upstream.asFlux().doOnRequest(ignored -> subscribed.countDown()));
        var stream = service.submit(7L, SESSION, turn(0, TURN));
        assertThat(updates).isEmpty();
        var result = stream.doOnNext(ignored -> relayed.countDown()).collectList().toFuture();
        try {
            assertThat(subscribed.await(5, TimeUnit.SECONDS)).isTrue();
            upstream.tryEmitNext(frame("question", Map.of("question", "下一题"))).orThrow();
            upstream.tryEmitNext(frame("report", Map.of("overallScore", 80))).orThrow();
            assertThat(relayed.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(updates).hasSize(1);
            verify(sessions, never()).updateById(any(InterviewSessionEntity.class));
            assertThatThrownBy(() -> names(service.submit(7L, SESSION, turn(0, "turn-test-0002"))))
                    .isInstanceOf(BusinessException.class);
            verify(ai, times(1)).internalStream(eq(BASE + "/turn"), any());
            upstream.tryEmitNext(frame("done", waiting(SESSION, 1, TURN))).orThrow();
            upstream.tryEmitComplete().orThrow();
            assertThat(result.get(5, TimeUnit.SECONDS)).extracting(ServerSentEvent::event)
                    .containsExactly("question", "report", "done");
            assertThat(updates.getLast().fields()).containsEntry("adaptive_turn", 1).containsEntry("adaptive_last_turn_id", TURN);
            assertClaimedCommit(updates.getLast(), TURN);
        } finally { result.cancel(true); }
    }

    @Test void missingOwnedSessionRejectsSubmitFinishAndDetailBeforeAiAccess() {
        when(sessions.selectOne(any())).thenAnswer(call -> {
            LambdaQueryWrapper<InterviewSessionEntity> query = call.getArgument(0);
            assertThat(query.getSqlSegment()).contains("account_id", "session_id", "mode");
            assertThat(query.getParamNameValuePairs().values()).contains(99L, SESSION, "ADAPTIVE");
            return null;
        });
        assertThatThrownBy(() -> service.submit(99L, SESSION, turn(0, TURN))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.finish(99L, SESSION, turn(0, TURN))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.detail(99L, SESSION)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(ai); assertThat(updates).isEmpty();
    }

    @Test void syncedIdleDetailDoesNotWriteAgain() throws Exception {
        var state = waiting(SESSION, 0, "");
        when(ai.internalRequest(eq(HttpMethod.POST), eq(BASE + "/detail"), any(), eq(JsonNode.class)))
                .thenReturn(wireJson.readTree(json.writeValueAsString(state)));
        row.setAdaptiveTurnStatus("IDLE"); row.setStatus("IN_PROGRESS");

        var result = service.detail(7L, SESSION);

        assertThat(result.get("turn")).isEqualTo(0);
        verify(sessions, never()).update(isNull(), ArgumentMatchers.<Wrapper<InterviewSessionEntity>>any());
    }

    @Test void syncedEvaluatedDetailDoesNotWriteOrReplaceCompletionTime() throws Exception {
        var completedAt = java.time.LocalDateTime.of(2026, 1, 2, 3, 4);
        row.setStatus("EVALUATED"); row.setEvaluateStatus("COMPLETED"); row.setAdaptiveTurn(1);
        row.setCompletedAt(completedAt);
        var state = new HashMap<String,Object>(waiting(SESSION, 1, TURN));
        state.put("status", "COMPLETED"); state.put("waitingForAnswer", false);
        state.put("report", Map.of("overallScore", 90)); state.put("history", List.of(Map.of(
                "question", "Q", "answer", "A", "topic", "Java", "score", 90, "feedback", "OK")));
        when(ai.internalRequest(eq(HttpMethod.POST), eq(BASE + "/detail"), any(), eq(JsonNode.class)))
                .thenReturn(wireJson.readTree(json.writeValueAsString(state)));

        service.detail(7L, SESSION);

        verify(sessions, never()).update(isNull(), ArgumentMatchers.<Wrapper<InterviewSessionEntity>>any());
        assertThat(row.getCompletedAt()).isEqualTo(completedAt);
    }

    @Test void createRequestIdCannotReplayAnotherAccountsSession() {
        assertThatThrownBy(() -> service.create(99L, new AdaptiveInterviewRequest(
                "Java", "mid", null, "", "后端", "create-test-0001"))).isInstanceOf(BusinessException.class);
        verifyNoInteractions(ai, resumes);
        verify(sessions, never()).insert(any(InterviewSessionEntity.class));
    }

    @Test void sameTurnReplaysSavedDoneEvenWithOldExpectedTurnWithoutCallingAi() throws Exception {
        String saved = json.writeValueAsString(waiting(SESSION, 1, TURN));
        row.setAdaptiveTurn(1); row.setAdaptiveLastTurnId(TURN); row.setAdaptiveLastTurnResultJson(saved);
        var result = service.submit(7L, SESSION, turn(0, TURN)).collectList().block(TIMEOUT);
        assertThat(result).singleElement().satisfies(frame -> {
            assertThat(frame.event()).isEqualTo("done"); assertThat(frame.data()).isEqualTo(saved);
        });
        verifyNoInteractions(ai); assertThat(updates).isEmpty();
    }

    @Test void differentTurnWithStaleExpectedIndexIsRejectedBeforeClaim() {
        row.setAdaptiveTurn(1);
        assertThatThrownBy(() -> service.submit(7L, SESSION, turn(0, TURN)))
                .isInstanceOf(BusinessException.class).hasMessageContaining("轮次");
        verifyNoInteractions(ai); assertThat(updates).isEmpty();
    }

    @Test void completedDoneSavesAdaptiveAndLegacyReportInSameClaimedUpdate() throws Exception {
        var state = waiting(SESSION, 0, TURN);
        state.put("status", "COMPLETED"); state.put("waitingForAnswer", false);
        var report = new HashMap<String,Object>();
        report.put("sessionId", SESSION); report.put("totalQuestions", 0); report.put("overallScore", 82);
        report.put("overallFeedback", "总结");
        for (String key : List.of("categoryScores", "questionDetails", "strengths", "improvements", "referenceAnswers")) report.put(key, List.of());
        report.put("weakTopics", List.of("并发")); state.put("report", report);
        when(ai.internalStream(eq(BASE + "/turn"), any())).thenReturn(Flux.just(frame("done", state)));
        assertThat(names(service.finish(7L, SESSION, turn(0, TURN)))).containsExactly("done");
        assertThat(updates).hasSize(2);
        var fields = updates.getLast().fields();
        assertThat(fields).containsEntry("status", "EVALUATED").containsEntry("evaluate_status", "COMPLETED")
                .containsEntry("overall_score", 82).containsEntry("adaptive_turn", 0)
                .containsEntry("adaptive_last_turn_id", TURN).containsEntry("adaptive_turn_status", "IDLE");
        assertThat(json.readTree((String) fields.get("adaptive_report_json")).path("weakTopics").size()).isEqualTo(1);
        var legacy = json.readTree((String) fields.get("report_json"));
        assertThat(legacy.path("sessionId").asText()).isEqualTo(SESSION);
        assertThat(legacy.path("overallScore").asInt()).isEqualTo(82);
        assertThat(legacy.has("weakTopics")).isFalse();
        assertThat(fields.get("completed_at")).isNotNull(); assertClaimedCommit(updates.getLast(), TURN);
    }

    @Test void invalidDoneEnvelopeDoesNotCommitAndReleasesClaim() {
        when(ai.internalStream(eq(BASE + "/turn"), any())).thenReturn(Flux.just(
                frame("done", Map.of("status", "COMPLETED", "report", Map.of()))));
        assertThat(names(service.submit(7L, SESSION, turn(0, TURN)))).containsExactly("error");
        awaitRelease();
        assertThat(updates).noneSatisfy(update -> assertThat(update.fields()).containsKey("adaptive_state_json"));
    }

    @Test void upstreamFailureIsSafeAndReleasesClaimWithoutSavingReport() {
        when(ai.internalStream(eq(BASE + "/turn"), any())).thenReturn(Flux.error(new IllegalStateException("private-token-and-host")));
        var result = service.submit(7L, SESSION, turn(0, TURN)).collectList().block(TIMEOUT);
        assertThat(result).singleElement().satisfies(frame -> {
            assertThat(frame.event()).isEqualTo("error");
            assertThat(frame.data()).doesNotContain("private-token-and-host", "IllegalStateException");
        });
        awaitRelease();
        assertThat(updates).noneSatisfy(update -> assertThat(update.fields()).containsKey("report_json"));
    }

    private AdaptiveTurnRequest turn(int expected, String id) { return new AdaptiveTurnRequest(expected, id, "合成回答", false); }
    private List<String> names(Flux<ServerSentEvent<String>> stream) {
        return stream.map(ServerSentEvent::event).collectList().block(TIMEOUT);
    }
    private ServerSentEvent<JsonNode> frame(String name, Object data) {
        return ServerSentEvent.<JsonNode>builder(wireJson.valueToTree(data)).event(name).build();
    }
    private Map<String,Object> waiting(String session, int turn, String id) {
        var state = new HashMap<String,Object>();
        state.put("sessionId", session); state.put("status", "WAITING"); state.put("waitingForAnswer", true);
        state.put("turn", turn); state.put("lastTurnId", id); state.put("report", null);
        state.put("question", "下一题"); state.put("focus", "Java"); state.put("history", List.of()); return state;
    }
    private Update capture(LambdaUpdateWrapper<InterviewSessionEntity> wrapper) {
        String where = wrapper.getSqlSegment();
        var params = new HashMap<>(wrapper.getParamNameValuePairs());
        var fields = new HashMap<String,Object>();
        for (String assignment : wrapper.getSqlSet().split(",")) {
            String[] parts = assignment.split("=", 2);
            String key = parts[1].substring(parts[1].lastIndexOf('.') + 1, parts[1].length() - 1);
            fields.put(parts[0], params.get(key));
        }
        return new Update(where, params, fields);
    }
    private void assertClaimedCommit(Update update, String claim) {
        assertThat(update.where()).contains("session_id", "account_id", "mode", "adaptive_turn_status", "adaptive_claimed_turn_id", "adaptive_turn");
        assertThat(update.params().values()).contains(7L, "ADAPTIVE", "PROCESSING", claim, 0);
    }
    private void awaitRelease() {
        verify(sessions, timeout(5000).atLeast(2)).update(isNull(), ArgumentMatchers.<Wrapper<InterviewSessionEntity>>any());
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (updates.size() < 2 && System.nanoTime() < deadline) Thread.onSpinWait();
        assertThat(updates).hasSize(2);
        assertThat(updates.getLast().fields()).containsEntry("adaptive_turn_status", "IDLE");
    }
}
