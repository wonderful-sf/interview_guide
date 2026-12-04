package com.scnu.interview_guide.modules.interview;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.interview.dto.CreateInterviewRequest;
import com.scnu.interview_guide.modules.interview.dto.InterviewQuestionDTO;
import com.scnu.interview_guide.modules.interview.entity.InterviewSessionEntity;
import com.scnu.interview_guide.modules.interview.service.InterviewPersistenceService;
import com.scnu.interview_guide.modules.interview.service.InterviewSessionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 新面试会话必须带账号归属，保证其他求职者无法查看、答题或删除。 */
@SpringBootTest(properties = {
        "app.resume.analysis.enabled=false", "app.interview.evaluation.enabled=false",
        "app.embedding.enabled=true",
        "app.storage.access-key=test-access", "app.storage.secret-key=test-secret"
})
@Transactional
class InterviewAccountOwnershipTests {

    @Autowired private InterviewPersistenceService persistence;
    @Autowired private InterviewSessionService sessions;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void generalInterviewStoresTheCreatorAccountEvenWhenAccountScopedIsFalse() {
        long alice = account("cand-alice");
        // 前端不传 accountScoped，默认 false；旧实现会把 account_id 落成 NULL。
        var request = new CreateInterviewRequest("", 3, null, true, "java-backend", "mid",
                null, null, null);

        InterviewSessionEntity created = persistence.create(alice, request, "简历正文", questions());

        assertThat(created.getAccountId()).isEqualTo(alice);
        assertThat(jdbc.queryForObject("SELECT account_id FROM interview_sessions WHERE session_id = ?",
                Long.class, created.getSessionId())).isEqualTo(alice);
    }

    @Test
    void knowledgeBaseInterviewStoresTheCreatorAccount() {
        long bob = account("cand-bob");

        var created = sessions.createSessionFromQuestions(questions(), "knowledge-base", "mid", 4321L,
                "Redis", bob);

        assertThat(jdbc.queryForObject("SELECT account_id FROM interview_sessions WHERE session_id = ?",
                Long.class, created.sessionId())).isEqualTo(bob);
    }

    @Test
    void anotherCandidateCannotOpenOrDeleteTheSession() {
        long owner = account("cand-owner");
        long intruder = account("cand-intruder");
        var created = sessions.createSessionFromQuestions(questions(), "knowledge-base", "mid", 4321L,
                "Redis", owner);

        // 账号已绑定，历史「无主会话」的兼容分支不再对这条记录生效。
        assertThatThrownBy(() -> persistence.requireAccessible(created.sessionId(), intruder))
                .isInstanceOf(BusinessException.class);
        persistence.requireAccessible(created.sessionId(), owner);
    }

    @Test
    void anonymousCreationKeepsNullOwnershipForHistoricalCompatibility() {
        // 未登录（如内部调用或旧测试）仍允许落 NULL，由 visibleTo 的旧规则处理。
        var created = sessions.createSessionFromQuestions(questions(), "knowledge-base", "mid", 4321L,
                "Redis", null);

        assertThat(jdbc.queryForObject("SELECT account_id FROM interview_sessions WHERE session_id = ?",
                Long.class, created.sessionId())).isNull();
    }

    private List<InterviewQuestionDTO> questions() {
        return List.of(
                InterviewQuestionDTO.fromQuestionBank(0, "事务问题", "MySQL", "MySQL", "事务",
                        "参考答案", List.of("要点"), "评分规则", "来源"),
                InterviewQuestionDTO.fromQuestionBank(1, "索引问题", "MySQL", "MySQL", "索引",
                        "参考答案", List.of("要点"), "评分规则", "来源"),
                InterviewQuestionDTO.fromQuestionBank(2, "锁问题", "MySQL", "MySQL", "锁",
                        "参考答案", List.of("要点"), "评分规则", "来源"));
    }

    private long account(String username) {
        return jdbc.queryForObject("""
                INSERT INTO hireu_accounts (username, password_hash, nickname, role, enabled)
                VALUES (?, 'test-only', ?, 'CANDIDATE', TRUE) RETURNING id
                """, Long.class, username, username);
    }
}
