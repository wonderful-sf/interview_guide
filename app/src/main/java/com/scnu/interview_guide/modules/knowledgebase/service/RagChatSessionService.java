package com.scnu.interview_guide.modules.knowledgebase.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.knowledgebase.dto.RagChatDTO.*;
import com.scnu.interview_guide.modules.knowledgebase.dto.QueryRequest;
import com.scnu.interview_guide.modules.knowledgebase.dto.RagMessage;
import com.scnu.interview_guide.modules.knowledgebase.entity.*;
import com.scnu.interview_guide.modules.knowledgebase.mapper.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;

/** 会话CRUD与多轮消息生命周期；短事务通过模板显式划定，不包裹模型等待。 */
@Service
@RequiredArgsConstructor
public class RagChatSessionService {
    private final RagChatSessionMapper sessions;
    private final RagChatMessageMapper messages;
    private final KnowledgeBaseMapper knowledgeBases;
    private final KnowledgeBaseListService listService;
    private final KnowledgeBaseQueryService queryService;
    private final TransactionTemplate transactions;
    private final ConcurrentMap<Long, Turn> activeTurns = new ConcurrentHashMap<>();

    /** 校验已完成文档，按选择顺序创建会话；默认标题取首个文档名。 */
    public SessionDTO createSession(Long accountId, CreateSessionRequest request) {
        return transactions.execute(status -> {
            List<Long> ids = validKnowledgeBases(request.knowledgeBaseIds());
            var session = new RagChatSessionEntity();
            session.setAccountId(accountId);
            String defaultTitle = listService.getKnowledgeBaseNames(ids).getFirst() + (ids.size() > 1 ? " 等知识库问答" : " 问答");
            session.setTitle(request.title() == null || request.title().isBlank()
                    ? defaultTitle.substring(0, Math.min(255, defaultTitle.length())) : title(request.title()));
            session.setMessageCount(0); session.setIsPinned(false);
            session.setCreatedAt(LocalDateTime.now()); session.setUpdatedAt(session.getCreatedAt());
            sessions.insert(session);
            setKnowledgeBases(session.getId(), ids);
            return new SessionDTO(session.getId(), session.getTitle(), ids, session.getCreatedAt());
        });
    }

    /** 置顶优先、更新时间倒序；仅查询关联文档名称，不加载正文。 */
    public List<SessionListItemDTO> listSessions(Long accountId) {
        return sessions.selectList(Wrappers.<RagChatSessionEntity>lambdaQuery()
                .eq(RagChatSessionEntity::getAccountId, accountId)
                .orderByDesc(RagChatSessionEntity::getIsPinned, RagChatSessionEntity::getUpdatedAt, RagChatSessionEntity::getId))
                .stream().map(session -> {
                    var ids = sessions.knowledgeBaseIds(session.getId());
                    return new SessionListItemDTO(session.getId(), session.getTitle(), session.getMessageCount(),
                            ids.isEmpty() ? List.of() : listService.getKnowledgeBaseNames(ids), session.getUpdatedAt(), session.getIsPinned());
                }).toList();
    }

    /** 详情返回元数据与有序消息；超过最长运行期限的遗留占位在短事务中收尾。 */
    public SessionDetailDTO getSessionDetail(Long accountId, Long id) {
        return transactions.execute(status -> {
            var session = required(accountId, id);
            messages.recoverStale(id);
            var kbs = sessions.knowledgeBaseIds(id).stream().map(listService::getKnowledgeBase).toList();
            var history = messages.selectList(Wrappers.<RagChatMessageEntity>lambdaQuery()
                    .eq(RagChatMessageEntity::getSessionId, id).orderByAsc(RagChatMessageEntity::getMessageOrder)).stream()
                    .map(m -> new MessageDTO(m.getId(), m.getType().toLowerCase(Locale.ROOT), m.getContent(), m.getCreatedAt(), m.getStatus())).toList();
            return new SessionDetailDTO(id, session.getTitle(), kbs, history, session.getCreatedAt(), session.getUpdatedAt());
        });
    }

    /** 修改标题，使用会话行锁避免覆盖并行消息计数。 */
    public void updateSessionTitle(Long accountId, Long id, String value) {
        transactions.executeWithoutResult(status -> {
            var session = required(accountId, id); session.setTitle(title(value)); touch(session);
        });
    }

    /** 原子切换置顶状态。 */
    public void togglePin(Long accountId, Long id) {
        transactions.executeWithoutResult(status -> {
            var session = required(accountId, id); session.setIsPinned(!session.getIsPinned()); touch(session);
        });
    }

    /** 替换有序知识库范围；生成过程中禁止改动，避免回答与范围不一致。 */
    public void updateSessionKnowledgeBases(Long accountId, Long id, List<Long> selected) {
        transactions.executeWithoutResult(status -> {
            var session = required(accountId, id); ensureIdle(id);
            var ids = validKnowledgeBases(selected);
            sessions.clearKnowledgeBases(id); setKnowledgeBases(id, ids); touch(session);
        });
    }

    /** 级联删除关联和消息；进行中的回答迟到后不会重新创建任何数据。 */
    public void deleteSession(Long accountId, Long id) {
        transactions.executeWithoutResult(status -> {
            required(accountId, id);
            sessions.deleteById(id);
        });
    }

    /** 每次订阅独立准备一轮；完成/异常/取消均先持久化收尾，再结束资源生命周期。 */
    public Flux<String> sendMessageStream(Long accountId, Long id, String question) {
        return Flux.usingWhen(
                Mono.fromCallable(() -> prepareTurn(accountId, id, question))
                        .doOnNext(turn -> activeTurns.put(turn.sessionId(), turn)).subscribeOn(Schedulers.boundedElastic()),
                turn -> queryService.answerQuestionStream(new QueryRequest(turn.ids(), turn.question()), turn.history())
                        .doOnNext(turn.content()::append)
                        .takeUntilOther(turn.cancelSignal().asMono())
                        // 整轮最长180秒，不因不断收到分块而无限延长。
                        .takeUntilOther(Mono.delay(Duration.ofSeconds(180)).flatMap(ignored ->
                                Mono.error(new BusinessException(ErrorCode.KNOWLEDGE_BASE_QUERY_FAILED, "回答生成超时")))),
                turn -> finishAsync(turn, turn.cancelled().get() ? "CANCELLED" : "COMPLETED"),
                (turn, error) -> finishAsync(turn, "FAILED"),
                turn -> finishAsync(turn, "CANCELLED"));
    }

    /** 显式停止本实例正在生成的一轮，不依赖代理是否及时转发浏览器断连。 */
    public void cancelMessage(Long accountId, Long id) {
        transactions.executeWithoutResult(status -> {
            required(accountId, id);
            var turn = activeTurns.get(id);
            if (turn != null) {
                turn.cancelled().set(true);
                turn.cancelSignal().tryEmitEmpty();
            }
        });
    }

    /** 先锁会话再分配连续序号，历史只取当前轮之前最近五个成功问答对。 */
    private Turn prepareTurn(Long accountId, Long id, String question) {
        if (question == null || question.isBlank() || question.length() > 20000) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写不超过20000字符的问题");
        }
        return transactions.execute(status -> {
            var session = required(accountId, id); ensureIdle(id);
            List<Long> ids = validKnowledgeBases(sessions.knowledgeBaseIds(id));
            int order = session.getMessageCount();
            var previous = new ArrayList<>(messages.recentHistory(id, order));
            Collections.reverse(previous);
            List<RagMessage> history = previous.stream().map(m -> new RagMessage(
                    "USER".equals(m.getType()) ? "user" : "assistant", m.getContent())).toList();
            insertMessage(id, "USER", question.trim(), order, "COMPLETED");
            var assistant = insertMessage(id, "ASSISTANT", "", order+1, "PROCESSING");
            session.setMessageCount(order+2); touch(session);
            return new Turn(id, assistant.getId(), ids, question.trim(), history, new StringBuffer(),
                    Sinks.empty(), new AtomicBoolean());
        });
    }

    /** 收尾转到允许阻塞的线程池，成功终止信号必须等到保存完成。 */
    private Mono<Void> finishAsync(Turn turn, String result) {
        return Mono.fromRunnable(() -> transactions.executeWithoutResult(status -> {
            var session = sessions.findForUpdate(turn.sessionId());
            if (session == null) return;
            String content = turn.content().toString();
            if (!"COMPLETED".equals(result)) {
                content += (content.isBlank() ? "" : "\n\n") + ("CANCELLED".equals(result)
                        ? "【已中断】回答生成已取消" : "【错误】回答生成失败，请重试");
            }
            messages.update(Wrappers.<RagChatMessageEntity>lambdaUpdate()
                    .eq(RagChatMessageEntity::getId, turn.messageId()).eq(RagChatMessageEntity::getStatus, "PROCESSING")
                    .set(RagChatMessageEntity::getContent, content).set(RagChatMessageEntity::getStatus, result)
                    .set(RagChatMessageEntity::getUpdatedAt, LocalDateTime.now()));
            touch(session);
        })).subscribeOn(Schedulers.boundedElastic())
                .doFinally(signal -> activeTurns.remove(turn.sessionId(), turn)).then();
    }

    /** 只锁定当前登录账号拥有的会话。 */
    private RagChatSessionEntity required(Long accountId, Long id) {
        var session = sessions.findOwnedForUpdate(id, accountId);
        if (session == null) throw new BusinessException(ErrorCode.NOT_FOUND, "会话不存在");
        return session;
    }

    /** 恢复遗留占位后阻止同一会话同时发送第二轮。 */
    private void ensureIdle(Long id) {
        messages.recoverStale(id);
        if (messages.selectCount(Wrappers.<RagChatMessageEntity>lambdaQuery()
                .eq(RagChatMessageEntity::getSessionId, id).eq(RagChatMessageEntity::getStatus, "PROCESSING")) > 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "当前会话正在回答，请等待完成或取消后重试");
        }
    }

    /** 只接受非空、正数且已向量化的文档，去重保留选择顺序。 */
    private List<Long> validKnowledgeBases(List<Long> selected) {
        if (selected == null || selected.isEmpty() || selected.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择已完成向量化的知识库");
        }
        var ids = selected.stream().distinct().toList();
        long count = knowledgeBases.selectCount(Wrappers.<KnowledgeBaseEntity>lambdaQuery()
                .in(KnowledgeBaseEntity::getId, ids).eq(KnowledgeBaseEntity::getVectorStatus, "COMPLETED"));
        if (count != ids.size()) throw new BusinessException(ErrorCode.BAD_REQUEST, "部分知识库不存在或尚未完成向量化");
        return ids;
    }

    /** 保存有序知识库关联。 */
    private void setKnowledgeBases(Long id, List<Long> selected) {
        for (int i=0; i<selected.size(); i++) sessions.addKnowledgeBase(id, selected.get(i), i);
    }

    /** 插入消息并获取数据库生成的ID。 */
    private RagChatMessageEntity insertMessage(Long id, String type, String content, int order, String status) {
        var message = new RagChatMessageEntity();
        message.setSessionId(id); message.setType(type); message.setContent(content);
        message.setMessageOrder(order); message.setStatus(status);
        message.setCreatedAt(LocalDateTime.now()); message.setUpdatedAt(message.getCreatedAt());
        messages.insert(message); return message;
    }

    /** 标题与数据库长度保持一致。 */
    private String title(String value) {
        if (value == null || value.isBlank() || value.trim().length() > 255) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "标题须为1到255字符");
        }
        return value.trim();
    }

    /** 会话写入同步更新时间。 */
    private void touch(RagChatSessionEntity session) {
        session.setUpdatedAt(LocalDateTime.now()); sessions.updateById(session);
    }

    private record Turn(Long sessionId, Long messageId, List<Long> ids, String question,
                        List<RagMessage> history, StringBuffer content, Sinks.Empty<Void> cancelSignal,
                        AtomicBoolean cancelled) {}
}
