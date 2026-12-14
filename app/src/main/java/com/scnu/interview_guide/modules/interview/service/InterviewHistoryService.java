package com.scnu.interview_guide.modules.interview.service;

import com.scnu.interview_guide.infrastructure.redis.InterviewSessionCache;
import com.scnu.interview_guide.infrastructure.export.PdfExportService;
import com.scnu.interview_guide.modules.interview.dto.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
@RequiredArgsConstructor
public class InterviewHistoryService {
    private final InterviewPersistenceService persistence;
    private final AdaptiveInterviewService adaptive;
    private final InterviewSessionCache cache;
    private final PdfExportService pdf;

    /** 返回轻量面试列表，供页面轮询评估进度。 */
    public List<SessionListItemDTO> list(Long accountId) {
        return persistence.listVisibleTo(accountId).stream().map(SessionListItemDTO::from).toList();
    }

    /** 返回题目、草稿、逐题评价以及最终报告。 */
    public InterviewDetailDTO detail(String id) {
        var e = persistence.require(id);
        var questions = persistence.questionsWithAnswers(e);
        var report = e.getReportJson() == null ? null : persistence.report(e);
        var answerDetails = persistence.findAnswers(id).stream().map(a -> {
            var q = questions.get(a.getQuestionIndex());
            var reference = report == null ? null : report.referenceAnswers().stream()
                    .filter(r -> r.questionIndex() == a.getQuestionIndex()).findFirst().orElse(null);
            return new InterviewDetailDTO.AnswerDetailDTO(q.questionIndex(), q.question(), q.category(), a.getUserAnswer(),
                    a.getScore(), a.getFeedback(), reference == null ? null : reference.referenceAnswer(),
                    reference == null ? List.of() : reference.keyPoints(), a.getAnsweredAt());
        }).toList();
        if ("ADAPTIVE".equals(e.getMode()) && report != null) {
            answerDetails = report.questionDetails().stream().map(a -> {
                var reference = report.referenceAnswers().stream().filter(r -> r.questionIndex() == a.questionIndex()).findFirst();
                return new InterviewDetailDTO.AnswerDetailDTO(a.questionIndex(), a.question(), a.category(), a.userAnswer(),
                        a.score(), a.feedback(), reference.map(InterviewReportDTO.ReferenceAnswer::referenceAnswer).orElse(null),
                        reference.map(InterviewReportDTO.ReferenceAnswer::keyPoints).orElse(List.of()), e.getCompletedAt());
            }).toList();
        }
        return new InterviewDetailDTO(e.getId(), id, e.getTotalQuestions(), e.getStatus(), e.getEvaluateStatus(),
                e.getEvaluateError(), e.getOverallScore(), e.getSourceType(), e.getKnowledgeBaseId(),
                report == null ? null : report.overallFeedback(), e.getCreatedAt(), e.getCompletedAt(), questions,
                report == null ? List.of() : report.strengths(), report == null ? List.of() : report.improvements(),
                report == null ? List.of() : report.referenceAnswers(), answerDetails);
    }

    /** 导出已经保存的报告，不在 GET 中重新评估。 */
    public byte[] export(String id) { return pdf.exportInterview(persistence.report(persistence.require(id))); }

    /** 按会话模式删除；动态面试还要清理 Python 检查点与派生记忆。 */
    public void delete(String id, Long accountId) {
        var session = persistence.require(id);
        if ("ADAPTIVE".equals(session.getMode())) adaptive.delete(accountId, id);
        else persistence.delete(id);
        cache.evict(id);
    }
}
