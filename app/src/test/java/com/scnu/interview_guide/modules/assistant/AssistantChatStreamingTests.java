package com.scnu.interview_guide.modules.assistant;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.modules.assistant.dto.AssistantChatDTO.ConfirmRequest;
import com.scnu.interview_guide.modules.assistant.dto.AssistantChatDTO.SendRequest;
import com.scnu.interview_guide.modules.assistant.service.AssistantChatService;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
        "app.ai.providers-enabled=false", "app.resume.analysis.enabled=false",
        "app.interview.evaluation.enabled=false", "app.knowledge-base.vectorization.enabled=false",
        "app.knowledge-base.question-generation.enabled=false", "app.storage.auto-create-bucket=false",
        "app.storage.access-key=test-access", "app.storage.secret-key=test-secret"
})
class AssistantChatStreamingTests {
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final String QUESTION = "准备模拟面试";
    private static final SendRequest SEND = new SendRequest(QUESTION, 0);
    private static final ConfirmRequest CANCEL = new ConfirmRequest("cancel", null, null, null, null);

    @Autowired private AssistantChatService chat;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @MockitoBean private PythonAiClient python;
    private long owner;
    private long other;
    private long hr;
    private long id;
    private String thread;

    @BeforeEach
    void createSession() {
        owner = createAccount("CANDIDATE");
        other = createAccount("CANDIDATE");
        hr = createAccount("HR");
        id = chat.create(owner).id();
        thread = "assistant-session-" + id;
    }

    @AfterEach
    void removeTestAccounts() {
        jdbc.update("DELETE FROM assistant_sessions WHERE account_id IN (?, ?, ?)", owner, other, hr);
        jdbc.update("DELETE FROM hireu_accounts WHERE id IN (?, ?, ?)", owner, other, hr);
    }

    @Test
    void savesInterruptAndRetainsItOnErrorThenCommitsTheCompleteRetryTurn() {
        arrangeInterrupt();
        var detail = chat.detail(owner, id);
        assertThat(detail.turns()).isEmpty();
        assertThat(detail.pendingInterrupt().question()).isEqualTo(QUESTION);
        assertThat(detail.pendingInterrupt().expectedTurnCount()).isZero();
        assertThat(detail.pendingInterrupt().payload()).containsEntry("questionCount", 6);
        assertThat(frameNames(chat.stream(candidate(owner), id, SEND))).containsExactly("error");
        var confirm = new ConfirmRequest("confirm", "senior", 8, null, null);
        when(python.resumeCandidateAssistant(thread, owner, "confirm", "senior", 8))
                .thenReturn(Flux.just(frame("stage", """
                        {"stage":"CREATING_INTERVIEW"}
                        """), frame("error", """
                        {"code":502,"message":"出题失败"}
                        """)))
                .thenReturn(Flux.just(done("已创建", """
                        [{"type":"MOCK_INTERVIEW","title":"Java","summary":"已创建","url":"/interview/session/42",
                          "actionLabel":"进入模拟面试","meta":{"sessionId":"42"}}]
                        """)));
        assertThat(frameNames(chat.confirm(candidate(owner), id, confirm))).containsExactly("stage", "error");
        assertThat(chat.detail(owner, id)).isEqualTo(detail);

        assertThat(frameNames(chat.confirm(candidate(owner), id, confirm))).containsExactly("done");
        var saved = chat.detail(owner, id);
        assertThat(saved.pendingInterrupt()).isNull();
        assertThat(saved.session().turnCount()).isEqualTo(1);
        assertThat(saved.turns()).singleElement().satisfies(turn -> {
            assertThat(turn.question()).isEqualTo(QUESTION);
            assertThat(turn.intent()).isEqualTo("MOCK_INTERVIEW");
            assertThat(turn.cards()).singleElement().satisfies(card ->
                    assertThat(card.url()).isEqualTo("/interview/session/42"));
        });
        assertThat(frameNames(chat.stream(candidate(owner), id, SEND))).containsExactly("error");
        verify(python, times(1)).streamCandidateAssistant(thread, owner, QUESTION, List.of());
    }

    @Test
    void routesHrSessionsToTheHrStreamAndForwardsEditedJobAndGreeting() {
        long hrSession = chat.create(hr).id();
        String hrThread = "assistant-session-" + hrSession;
        when(python.streamHrAssistant(hrThread, hr, QUESTION, List.of())).thenReturn(Flux.just(
                frame("stage", "{\"stage\":\"START_CONVERSATION\"}"),
                frame("interrupt", """
                        {"actionType":"START_CONVERSATION","title":"确认发起沟通","summary":"小帆 · Java 后端",
                         "payload":{"candidateId":13,"jobId":9,"greeting":"你好"}}
                        """)));

        assertThat(frameNames(chat.stream(hrPrincipal(), hrSession, SEND)))
                .containsExactly("stage", "interrupt");
        verify(python, never()).streamCandidateAssistant(anyString(), anyLong(), anyString(), anyList());
        var pending = chat.detail(hr, hrSession).pendingInterrupt();
        assertThat(pending.actionType()).isEqualTo("START_CONVERSATION");
        assertThat(pending.payload()).containsEntry("candidateId", 13);

        when(python.resumeHrAssistant(hrThread, hr, "confirm", 21L, "改过的招呼语"))
                .thenReturn(Flux.just(done("已发起", """
                        [{"type":"CONVERSATION","title":"Go 后端","summary":"已发起","url":"/messages/99",
                          "actionLabel":"前往沟通","meta":{"conversationId":99,"reused":false}}]
                        """)));
        var confirm = new ConfirmRequest("confirm", null, null, 21L, "改过的招呼语");

        assertThat(frameNames(chat.confirm(hrPrincipal(), hrSession, confirm))).containsExactly("done");
        verify(python).resumeHrAssistant(hrThread, hr, "confirm", 21L, "改过的招呼语");
        verify(python, never()).resumeCandidateAssistant(anyString(), anyLong(), anyString(), any(), any());
        assertThat(chat.detail(hr, hrSession).turns()).singleElement().satisfies(turn ->
                assertThat(turn.cards()).singleElement().satisfies(card ->
                        assertThat(card.url()).isEqualTo("/messages/99")));
    }

    @Test
    void rejectsOtherAccountsAndConcurrentConfirmThenAllowsCancellationAndDeletesCheckpoint() throws Exception {
        assertThat(frameNames(chat.stream(candidate(other), id, SEND))).containsExactly("error");
        verify(python, never()).streamCandidateAssistant(anyString(), anyLong(), anyString(), anyList());
        arrangeInterrupt();
        assertThat(frameNames(chat.confirm(candidate(other), id, CANCEL))).containsExactly("error");
        assertThatThrownBy(() -> chat.delete(other, id)).isInstanceOf(BusinessException.class);

        var waiting = Sinks.<ServerSentEvent<JsonNode>>one();
        var entered = new CountDownLatch(1);
        when(python.resumeCandidateAssistant(thread, owner, "cancel", null, null)).thenAnswer(call -> {
            entered.countDown();
            return waiting.asMono().flux();
        });
        var first = chat.confirm(candidate(owner), id, CANCEL).collectList().toFuture();
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        var otherConfirm = chat.confirm(candidate(other), id, CANCEL).collectList().block(TIMEOUT);
        assertThat(otherConfirm).singleElement().satisfies(frame -> {
            assertThat(frame.event()).isEqualTo("error");
            assertThat(json.readTree(frame.data()).path("code").asInt()).isEqualTo(404);
        });
        assertThatThrownBy(() -> chat.delete(other, id))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("会话不存在");
        assertThat(frameNames(chat.confirm(candidate(owner), id, CANCEL))).containsExactly("error");
        assertThatThrownBy(() -> chat.delete(owner, id)).isInstanceOf(BusinessException.class);
        waiting.tryEmitValue(done("已取消", "[]")).orThrow();
        assertThat(first.get(5, TimeUnit.SECONDS)).extracting(ServerSentEvent::event).containsExactly("done");
        assertThat(chat.detail(owner, id).pendingInterrupt()).isNull();
        verify(python).resumeCandidateAssistant(thread, owner, "cancel", null, null);

        doAnswer(call -> {
            assertThatThrownBy(() -> chat.detail(owner, id)).isInstanceOf(BusinessException.class);
            return null;
        }).when(python).deleteAssistantThread(thread);
        chat.delete(owner, id);
        verify(python).deleteAssistantThread(thread);
    }

    @Test
    void stillSavesTheTerminalFrameAfterTheBrowserDisconnects() throws Exception {
        arrangeInterrupt();
        var upstream = Sinks.many().unicast().<ServerSentEvent<JsonNode>>onBackpressureBuffer();
        var subscribed = new CountDownLatch(1);
        when(python.resumeCandidateAssistant(thread, owner, "cancel", null, null))
                .thenReturn(upstream.asFlux().doOnRequest(ignored -> subscribed.countDown()));

        var browser = chat.confirm(candidate(owner), id, CANCEL).subscribe();
        assertThat(subscribed.await(5, TimeUnit.SECONDS)).isTrue();
        browser.dispose();
        upstream.tryEmitNext(done("已取消", "[]")).orThrow();
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (chat.detail(owner, id).session().turnCount() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        var saved = chat.detail(owner, id);
        assertThat(saved.pendingInterrupt()).isNull();
        assertThat(saved.turns()).singleElement().satisfies(turn -> assertThat(turn.answer()).isEqualTo("已取消"));
    }

    private void arrangeInterrupt() {
        when(python.streamCandidateAssistant(thread, owner, QUESTION, List.of())).thenReturn(Flux.just(
                frame("stage", "{\"stage\":\"ROUTING\"}"), frame("chunk", "{\"text\":\"准备中\"}"),
                frame("interrupt", """
                        {"actionType":"MOCK_INTERVIEW","title":"面试草稿","summary":"Java",
                         "payload":{"questionCount":6}}
                        """)));
        assertThat(frameNames(chat.stream(candidate(owner), id, SEND)))
                .containsExactly("stage", "chunk", "interrupt");
    }

    private static AccountPrincipal candidate(long accountId) {
        return new AccountPrincipal(accountId, AccountRole.CANDIDATE, 0);
    }

    private AccountPrincipal hrPrincipal() {
        return new AccountPrincipal(hr, AccountRole.HR, 0);
    }

    private ServerSentEvent<JsonNode> done(String answer, String cards) {
        return frame("done", """
                {"answer":"%s","intent":"MOCK_INTERVIEW","cards":%s,
                 "needClarification":false,"clarifyQuestion":null}
                """.formatted(answer, cards));
    }

    private ServerSentEvent<JsonNode> frame(String name, String payload) {
        return ServerSentEvent.builder(json.readTree(payload)).event(name).build();
    }

    private List<String> frameNames(Flux<ServerSentEvent<String>> frames) {
        return frames.map(ServerSentEvent::event).collectList().block(TIMEOUT);
    }

    private long createAccount(String role) {
        return jdbc.queryForObject("""
                INSERT INTO hireu_accounts (username, password_hash, nickname, role, enabled)
                VALUES (?, 'test-only', '测试用户', ?, TRUE) RETURNING id
                """, Long.class, "p4-" + UUID.randomUUID().toString().substring(0, 16), role);
    }
}
