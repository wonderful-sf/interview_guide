package com.scnu.interview_guide.modules.assistant.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.modules.assistant.dto.AssistantChatDTO.*;
import com.scnu.interview_guide.modules.assistant.entity.AssistantSessionEntity;
import com.scnu.interview_guide.modules.assistant.entity.AssistantTurnEntity;
import com.scnu.interview_guide.modules.assistant.mapper.AssistantSessionMapper;
import com.scnu.interview_guide.modules.assistant.mapper.AssistantTurnMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
@Slf4j
public class AssistantChatService {
    private static final String NEW_SESSION = "新会话";
    private static final int HISTORY_TURNS = 5;

    private final AssistantSessionMapper sessions;
    private final AssistantTurnMapper turns;
    private final PythonAiClient pythonAi;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;
    private final Set<Long> activeStreams = ConcurrentHashMap.newKeySet();

    /** 按近期活动顺序列出本人会话。 */
    public List<Session> list(Long accountId) {
        return sessions.selectList(Wrappers.<AssistantSessionEntity>lambdaQuery()
                .eq(AssistantSessionEntity::getAccountId, accountId)
                .orderByDesc(AssistantSessionEntity::getUpdatedAt, AssistantSessionEntity::getId))
                .stream().map(AssistantChatService::sessionView).toList();
    }

    /** 新建空会话。 */
    @Transactional
    public Session create(Long accountId) {
        var session = new AssistantSessionEntity();
        session.setAccountId(accountId);
        session.setTitle(NEW_SESSION);
        session.setTurnCount(0);
        session.setUpdatedAt(LocalDateTime.now());
        sessions.insert(session);
        return sessionView(session);
    }

    /** 读取本人会话及截取至该会话版本的消息。 */
    @Transactional(readOnly = true)
    public Detail detail(Long accountId, Long id) {
        var session = requireSession(accountId, id);
        var messages = turns.selectList(Wrappers.<AssistantTurnEntity>lambdaQuery()
                .eq(AssistantTurnEntity::getSessionId, id)
                .le(AssistantTurnEntity::getTurnNumber, session.getTurnCount())
                .orderByAsc(AssistantTurnEntity::getTurnNumber));
        return new Detail(sessionView(session), messages.stream().map(this::turnView).toList(), pending(session));
    }

    /** 更新本人会话标题。 */
    @Transactional
    public Session rename(Long accountId, Long id, String title) {
        int changed = sessions.update(Wrappers.<AssistantSessionEntity>lambdaUpdate()
                .eq(AssistantSessionEntity::getId, id)
                .eq(AssistantSessionEntity::getAccountId, accountId)
                .set(AssistantSessionEntity::getTitle, title.strip())
                .set(AssistantSessionEntity::getUpdatedAt, LocalDateTime.now()));
        if (changed == 0) throw notFound();
        return sessionView(requireSession(accountId, id));
    }

    /** 删除本人会话，由数据库级联清理消息。 */
    public void delete(Long accountId, Long id) {
        requireSession(accountId, id);
        claimStream(id);
        try {
            transactions.executeWithoutResult(status -> {
                int removed = sessions.delete(Wrappers.<AssistantSessionEntity>lambdaQuery()
                        .eq(AssistantSessionEntity::getId, id)
                        .eq(AssistantSessionEntity::getAccountId, accountId));
                if (removed == 0) throw notFound();
            });
            try {
                pythonAi.deleteAssistantThread(threadId(id));
            } catch (RuntimeException error) {
                log.warn("助手会话已删除，Checkpoint 清理失败: sessionId={}", id, error);
            }
        } finally {
            activeStreams.remove(id);
        }
    }

    /** 先生成回答，再以短事务保存完整一轮，并校验会话版本。 */
    public Reply send(AccountPrincipal account, Long id, SendRequest input) {
        var session = requireSession(account.id(), id);
        int previousCount = session.getTurnCount();
        if (previousCount != input.expectedTurnCount()) throw staleSession();

        String question = input.question().strip();
        var output = pythonAi.generate("assistant-reply", Map.of(
                "role", account.role().name(), "question", question,
                "history", history(session)), ModelReply.class);
        if (output == null || output.text() == null || output.text().isBlank()) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "助手未返回有效回复，请重试");
        }

        return saveTurn(session, question, new ModelDone(output.text().strip(), "GENERAL_CHAT", List.of()));
    }

    /** 开始流式回答，待确认会话必须先恢复。 */
    public Flux<ServerSentEvent<String>> stream(Long accountId, Long id, SendRequest input) {
        return runStream(accountId, id, session -> {
            if (session.getTurnCount() != input.expectedTurnCount()) throw staleSession();
            if (session.getPendingInterruptJson() != null)
                throw new BusinessException(ErrorCode.BAD_REQUEST, "请先确认或取消当前操作");
            String question = input.question().strip();
            return relay(session, question, pythonAi.streamCandidateAssistant(threadId(id), accountId, question, history(session)));
        });
    }

    /** 恢复人工确认；上游失败时保留原待确认数据。 */
    public Flux<ServerSentEvent<String>> confirm(Long accountId, Long id, ConfirmRequest input) {
        return runStream(accountId, id, session -> {
            var pending = pending(session);
            if (pending == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "当前没有待确认的操作");
            return relay(session, pending.question(), pythonAi.resumeCandidateAssistant(
                    threadId(id), accountId, input.decision(), input.difficulty(), input.questionCount()));
        });
    }

    /** 同一会话只执行一个流，完成后释放；阻塞的数据库操作用 boundedElastic。 */
    private Flux<ServerSentEvent<String>> runStream(Long accountId, Long id,
                                                    Function<AssistantSessionEntity, Flux<ServerSentEvent<String>>> action) {
        return Flux.defer(() -> {
            var session = requireSession(accountId, id);
            claimStream(id);
            // 浏览器离开页面后仍接收终止帧，避免 Python 已完成而 Java 未提交。
            return Flux.defer(() -> action.apply(session))
                    .doOnTerminate(() -> activeStreams.remove(id)).replay(1).autoConnect(1);
        }).subscribeOn(Schedulers.boundedElastic()).onErrorResume(error -> {
            if (error instanceof BusinessException business) {
                return Flux.just(event("error", Map.of("code", business.getErrorCode().getCode(), "message", business.getMessage())));
            }
            log.warn("助手 SSE 处理失败: sessionId={}", id, error);
            return Flux.just(event("error", Map.of("code", 500, "message", "助手回复未完成，请重试")));
        });
    }

    /** 先提交状态，再对浏览器发送终止帧。 */
    private Flux<ServerSentEvent<String>> relay(AssistantSessionEntity session, String question,
                                               Flux<ServerSentEvent<JsonNode>> upstream) {
        return upstream.publishOn(Schedulers.boundedElastic())
                .map(frame -> switch (frame.event()) {
                    case "stage", "chunk", "error" -> event(frame.event(), frame.data());
                    case "interrupt" -> {
                        var model = json.treeToValue(frame.data(), ModelInterrupt.class);
                        var pending = new PendingInterrupt(model.actionType(), model.title(), model.summary(),
                                question, session.getTurnCount(), model.payload());
                        transactions.executeWithoutResult(status -> updateSession(session, session.getTurnCount(),
                                json.writeValueAsString(pending)));
                        yield event("interrupt", pending);
                    }
                    case "done" -> event("done", saveTurn(session, question, json.treeToValue(frame.data(), ModelDone.class)));
                    default -> throw new IllegalStateException("未知助手事件");
                })
                .concatWith(Flux.error(new IllegalStateException("Python 助手流提前结束")))
                .takeUntil(frame -> switch (frame.event()) {
                    case "done", "interrupt", "error" -> true;
                    default -> false;
                });
    }

    /** 同一事务更新会话并写入完整消息。 */
    private Reply saveTurn(AssistantSessionEntity session, String question, ModelDone output) {
        return transactions.execute(status -> {
            int next = session.getTurnCount() + 1;
            updateSession(session, next, null);
            var turn = new AssistantTurnEntity();
            turn.setSessionId(session.getId());
            turn.setTurnNumber(next);
            turn.setQuestion(question);
            turn.setAnswer(output.answer());
            turn.setIntent(output.intent());
            turn.setCardsJson(json.writeValueAsString(output.cards()));
            turns.insert(turn);
            return new Reply(sessionView(requireSession(session.getAccountId(), session.getId())), turnView(turn));
        });
    }

    /** 对比版本及待确认状态，避免旧流覆写已更新的会话。 */
    private void updateSession(AssistantSessionEntity session, int turnCount, String pendingJson) {
        var update = Wrappers.<AssistantSessionEntity>lambdaUpdate()
                .eq(AssistantSessionEntity::getId, session.getId())
                .eq(AssistantSessionEntity::getAccountId, session.getAccountId())
                .eq(AssistantSessionEntity::getTurnCount, session.getTurnCount())
                .set(AssistantSessionEntity::getTurnCount, turnCount)
                .set(AssistantSessionEntity::getPendingInterruptJson, pendingJson)
                .set(AssistantSessionEntity::getUpdatedAt, LocalDateTime.now());
        if (session.getPendingInterruptJson() == null) update.isNull(AssistantSessionEntity::getPendingInterruptJson);
        else update.eq(AssistantSessionEntity::getPendingInterruptJson, session.getPendingInterruptJson());
        if (sessions.update(update) != 1) throw staleSession();
    }

    /** 仅取已提交的最近五轮。 */
    private List<Map<String, String>> history(AssistantSessionEntity session) {
        int count = session.getTurnCount();
        return turns.selectList(Wrappers.<AssistantTurnEntity>lambdaQuery()
                .eq(AssistantTurnEntity::getSessionId, session.getId())
                .le(AssistantTurnEntity::getTurnNumber, count)
                .gt(AssistantTurnEntity::getTurnNumber, count - HISTORY_TURNS)
                .orderByAsc(AssistantTurnEntity::getTurnNumber))
                .stream().map(turn -> Map.of("question", turn.getQuestion(), "answer", turn.getAnswer())).toList();
    }

    private PendingInterrupt pending(AssistantSessionEntity session) {
        return session.getPendingInterruptJson() == null ? null
                : json.readValue(session.getPendingInterruptJson(), PendingInterrupt.class);
    }

    private void claimStream(Long id) {
        if (!activeStreams.add(id)) throw new BusinessException(ErrorCode.BAD_REQUEST, "会话正在处理，请稍后重试");
    }

    private static String threadId(Long id) { return "assistant-session-" + id; }

    private ServerSentEvent<String> event(String name, Object data) {
        return ServerSentEvent.builder(json.writeValueAsString(data)).event(name).build();
    }

    /** 查询本人会话，统一处理无权限和不存在的情况。 */
    private AssistantSessionEntity requireSession(Long accountId, Long id) {
        var session = sessions.selectOne(Wrappers.<AssistantSessionEntity>lambdaQuery()
                .eq(AssistantSessionEntity::getId, id)
                .eq(AssistantSessionEntity::getAccountId, accountId));
        if (session == null) throw notFound();
        return session;
    }

    private static BusinessException notFound() {
        return new BusinessException(ErrorCode.NOT_FOUND, "助手会话不存在");
    }

    private static BusinessException staleSession() {
        return new BusinessException(ErrorCode.BAD_REQUEST, "会话已更新，请打开会话查看最新消息后再发送");
    }

    private static Session sessionView(AssistantSessionEntity entity) {
        return new Session(entity.getId(), entity.getTitle(), entity.getTurnCount(), entity.getUpdatedAt());
    }

    private Turn turnView(AssistantTurnEntity entity) {
        List<Card> cards = entity.getCardsJson() == null ? List.of()
                : json.readValue(entity.getCardsJson(), new TypeReference<List<Card>>() {});
        return new Turn(entity.getTurnNumber(), entity.getQuestion(), entity.getAnswer(), entity.getIntent(), cards);
    }

    private record ModelInterrupt(String actionType, String title, String summary, Map<String, Object> payload) {}
    private record ModelDone(String answer, String intent, List<Card> cards, boolean needClarification, String clarifyQuestion) {
        private ModelDone(String answer, String intent, List<Card> cards) { this(answer, intent, cards, false, null); }
    }
    public record ModelReply(String text) {}
}
