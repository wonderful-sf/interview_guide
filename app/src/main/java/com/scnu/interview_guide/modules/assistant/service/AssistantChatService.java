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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class AssistantChatService {
    private static final String NEW_SESSION = "新会话";
    private static final int HISTORY_TURNS = 5;

    private final AssistantSessionMapper sessions;
    private final AssistantTurnMapper turns;
    private final PythonAiClient pythonAi;
    private final TransactionTemplate transactions;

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
        return new Detail(sessionView(session), messages.stream().map(AssistantChatService::turnView).toList());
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
    @Transactional
    public void delete(Long accountId, Long id) {
        int removed = sessions.delete(Wrappers.<AssistantSessionEntity>lambdaQuery()
                .eq(AssistantSessionEntity::getId, id)
                .eq(AssistantSessionEntity::getAccountId, accountId));
        if (removed == 0) throw notFound();
    }

    /** 先生成回答，再以短事务保存完整一轮，并校验会话版本。 */
    public Reply send(AccountPrincipal account, Long id, SendRequest input) {
        var session = requireSession(account.id(), id);
        int previousCount = session.getTurnCount();
        if (previousCount != input.expectedTurnCount()) throw staleSession();

        var history = turns.selectList(Wrappers.<AssistantTurnEntity>lambdaQuery()
                .eq(AssistantTurnEntity::getSessionId, id)
                .le(AssistantTurnEntity::getTurnNumber, previousCount)
                .gt(AssistantTurnEntity::getTurnNumber, previousCount - HISTORY_TURNS)
                .orderByAsc(AssistantTurnEntity::getTurnNumber));
        String question = input.question().strip();
        var output = pythonAi.generate("assistant-reply", Map.of(
                "role", account.role().name(), "question", question,
                "history", history.stream().map(turn -> Map.of("question", turn.getQuestion(), "answer", turn.getAnswer()))
                        .toList()), ModelReply.class);
        if (output == null || output.text() == null || output.text().isBlank()) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "助手未返回有效回复，请重试");
        }

        return transactions.execute(status -> {
            var update = Wrappers.<AssistantSessionEntity>lambdaUpdate()
                    .eq(AssistantSessionEntity::getId, id)
                    .eq(AssistantSessionEntity::getAccountId, account.id())
                    .eq(AssistantSessionEntity::getTurnCount, previousCount)
                    .set(AssistantSessionEntity::getTurnCount, previousCount + 1)
                    .set(AssistantSessionEntity::getUpdatedAt, LocalDateTime.now());
            if (sessions.update(update) == 0) throw staleSession();

            var turn = new AssistantTurnEntity();
            turn.setSessionId(id);
            turn.setTurnNumber(previousCount + 1);
            turn.setQuestion(question);
            turn.setAnswer(output.text().strip());
            turns.insert(turn);
            return new Reply(sessionView(requireSession(account.id(), id)), turnView(turn));
        });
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

    private static Turn turnView(AssistantTurnEntity entity) {
        return new Turn(entity.getTurnNumber(), entity.getQuestion(), entity.getAnswer());
    }

    public record ModelReply(String text) {}
}
