package com.scnu.interview_guide.modules.interview.service;

import com.scnu.interview_guide.common.ai.PromptSanitizer;
import com.scnu.interview_guide.common.exception.*;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.modules.interview.dto.*;
import com.scnu.interview_guide.modules.interview.dto.InterviewReportDTO.*;
import com.scnu.interview_guide.modules.interview.skill.InterviewSkillService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

/** 参考原项目按主问题/追问分组评估，再汇总；结果结构通过 entity 转换。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AnswerEvaluationService {
    private final ChatClient chatClient;
    private final ResourceLoader resources;
    private final PromptSanitizer sanitizer;
    private final InterviewSkillService skills;
    private final InterviewEvaluationProperties properties;
    private com.scnu.interview_guide.common.ai.LlmProviderRegistry registry;
    @org.springframework.beans.factory.annotation.Autowired
    void setRegistry(com.scnu.interview_guide.common.ai.LlmProviderRegistry registry) {this.registry=registry;}

    private record BatchReportDTO(String overallFeedback, List<String> strengths,
            List<String> improvements, List<QuestionEvalDTO> questionEvaluations) {}
    private record QuestionEvalDTO(Integer questionIndex, Integer score, String feedback,
            String referenceAnswer, List<String> keyPoints) {}
    private record SummaryDTO(String overallFeedback, List<String> strengths, List<String> improvements) {}

    /** 按题号校验每批结果，在 Java 内计算分数，避免采用模型编造的题面和平均分。 */
    public InterviewReportDTO evaluateInterview(String id, String resumeText, List<InterviewQuestionDTO> questions, String skillId) {
        return evaluateInterview(id,resumeText,questions,skillId,null);
    }

    /** 保留会话显式供应商；普通空选择按执行时默认模型评分。 */
    public InterviewReportDTO evaluateInterview(String id,String resumeText,List<InterviewQuestionDTO> questions,String skillId,String provider) {
        try {
            ChatClient selected=registry==null ? chatClient : registry.select(provider,chatClient);
            String resume = data("resume", limit(resumeText, 3000));
            String reference = questionReferences(questions);
            if(reference.isBlank()) reference = skills.buildEvaluationReferenceSectionSafe(skillId);
            else reference = data("question-references",reference);
            var evaluations = new HashMap<Integer, QuestionEvalDTO>();
            var reports = new ArrayList<BatchReportDTO>();
            for (var batch : batches(questions)) {
                String records = batch.stream().map(q -> "questionIndex=" + q.questionIndex()
                        + (q.isFollowUp() ? "（追问，针对 questionIndex=" + q.parentQuestionIndex() + "）" : "")
                        + "\n类别: " + q.category() + "\n问题: " + q.question() + "\n回答: "
                        + (q.userAnswer() == null ? "（未作答）" : q.userAnswer())).collect(Collectors.joining("\n\n"));
                String user = template("interview-evaluation-user.st").render(Map.of(
                        "resumeText", resume, "qaRecords", data("qa", records), "referenceContext", reference));
                BatchReportDTO result = selected.prompt().system(template("interview-evaluation-system.st").render())
                        .user(user).call().entity(BatchReportDTO.class);
                validateBatch(result, batch);
                reports.add(result);
                result.questionEvaluations().forEach(q -> evaluations.put(q.questionIndex(), q));
            }
            var details = new ArrayList<QuestionEvaluation>();
            var references = new ArrayList<ReferenceAnswer>();
            var categories = new LinkedHashMap<String, List<Integer>>();
            for (var q : questions) {
                var evaluation = evaluations.get(q.questionIndex());
                String answer = q.userAnswer() == null ? "" : q.userAnswer();
                int score = answer.isBlank() ? 0 : evaluation.score();
                String category = q.category() == null ? "综合能力" : q.category();
                details.add(new QuestionEvaluation(q.questionIndex(), q.question(), category, answer, score,
                        answer.isBlank() ? "未作答，计0分。" : evaluation.feedback()));
                references.add(new ReferenceAnswer(q.questionIndex(), q.question(),
                        q.referenceAnswer()==null || q.referenceAnswer().isBlank() ? evaluation.referenceAnswer() : q.referenceAnswer(),
                        q.referenceAnswer()==null || q.referenceAnswer().isBlank() ? evaluation.keyPoints() : q.keyPoints()==null ? List.of() : q.keyPoints()));
                categories.computeIfAbsent(category, key -> new ArrayList<>()).add(score);
            }
            var scores = categories.entrySet().stream().map(e -> new CategoryScore(e.getKey(),
                    (int)e.getValue().stream().mapToInt(Integer::intValue).average().orElse(0), e.getValue().size())).toList();
            SummaryDTO summary = new SummaryDTO(reports.stream().map(BatchReportDTO::overallFeedback).collect(Collectors.joining("\n")),
                    reports.stream().flatMap(b -> b.strengths().stream()).distinct().toList(),
                    reports.stream().flatMap(b -> b.improvements().stream()).distinct().toList());
            if (reports.size() > 1) summary = summarize(selected,summary, details, scores);
            return new InterviewReportDTO(id, questions.size(), (int)details.stream().mapToInt(QuestionEvaluation::score).average().orElse(0),
                    scores, details, summary.overallFeedback(), summary.strengths(), summary.improvements(), references);
        } catch (Exception e) {
            log.error("面试评估失败: sessionId={}", id, ErrorLogSanitizer.forLogging(e));
            throw new BusinessException(ErrorCode.INTERVIEW_EVALUATION_FAILED, "面试评估失败，请稍后重试");
        }
    }

    /** 优先使用题面快照里的答案、要点和评分规则，缺省时才使用Skill参考资料。 */
    private String questionReferences(List<InterviewQuestionDTO> questions) {
        return questions.stream().filter(q -> (q.referenceAnswer()!=null && !q.referenceAnswer().isBlank())
                        || (q.scoringRubric()!=null && !q.scoringRubric().isBlank()) || (q.keyPoints()!=null && !q.keyPoints().isEmpty()))
                .map(q -> "问题"+(q.questionIndex()+1)+"："+q.question()
                        +"\n参考答案："+(q.referenceAnswer()==null ? "" : q.referenceAnswer())
                        +"\n评分要点："+(q.keyPoints()==null ? List.of() : q.keyPoints())
                        +"\n评分规则："+(q.scoringRubric()==null ? "" : q.scoringRubric())).collect(Collectors.joining("\n\n"));
    }

    /** 主问题和它的追问不拆开，避免模型丢失上下文。 */
    private List<List<InterviewQuestionDTO>> batches(List<InterviewQuestionDTO> questions) {
        var result = new ArrayList<List<InterviewQuestionDTO>>();
        var group = new ArrayList<InterviewQuestionDTO>();
        var batch = new ArrayList<InterviewQuestionDTO>();
        int size = Math.max(1, properties.getBatchSize());
        for (var q : questions) {
            if (!q.isFollowUp() && !group.isEmpty()) {
                if (!batch.isEmpty() && batch.size() + group.size() > size) { result.add(batch); batch = new ArrayList<>(); }
                batch.addAll(group); group.clear();
            }
            group.add(q);
        }
        if (!batch.isEmpty() && batch.size() + group.size() > size) { result.add(batch); batch = new ArrayList<>(); }
        batch.addAll(group);
        if (!batch.isEmpty()) result.add(batch);
        if (result.isEmpty()) throw new BusinessException(ErrorCode.INTERVIEW_QUESTION_NOT_FOUND);
        return result;
    }

    /** 确保每道题恰好返回一个有效评价，漏题/重复/越界分数都作为评估失败。 */
    private void validateBatch(BatchReportDTO result, List<InterviewQuestionDTO> batch) {
        if (result == null || result.overallFeedback() == null || result.overallFeedback().isBlank()
                || !validTextList(result.strengths()) || !validTextList(result.improvements()) || result.questionEvaluations() == null)
            throw new IllegalArgumentException("评估结果不完整");
        Set<Integer> expected = batch.stream().map(InterviewQuestionDTO::questionIndex).collect(Collectors.toSet());
        Set<Integer> actual = new HashSet<>();
        for (var q : result.questionEvaluations()) {
            if (q == null || q.questionIndex() == null || !actual.add(q.questionIndex()) || q.score() == null
                    || q.score() < 0 || q.score() > 100 || q.feedback() == null || q.feedback().isBlank()
                    || q.referenceAnswer() == null || q.referenceAnswer().isBlank() || !validTextList(q.keyPoints()))
                throw new IllegalArgumentException("评估题目无效");
        }
        if (!expected.equals(actual)) throw new IllegalArgumentException("评估题号与问答不匹配");
    }

    /** 多批次额外汇总；汇总失败保留已经校验成功的逐题评价。 */
    private SummaryDTO summarize(ChatClient selected,SummaryDTO fallback, List<QuestionEvaluation> details, List<CategoryScore> categories) {
        try {
            SummaryDTO result = selected.prompt().system("基于逐题评价总结面试表现，不编造经历，给出整体反馈、优势和改进方向。")
                    .user(data("evaluation", "分类分数：" + categories + "\n逐题评价：" + details + "\n初始结论：" + fallback))
                    .call().entity(SummaryDTO.class);
            if (result != null && result.overallFeedback() != null && !result.overallFeedback().isBlank()
                    && validTextList(result.strengths()) && validTextList(result.improvements())) return result;
        } catch (RuntimeException e) { log.warn("汇总失败，保留批次结论: {}", ErrorLogSanitizer.summarize(e)); }
        return fallback;
    }

    /** 列表允许为空，但不能包含空项，避免成功结果在展示或导出时失败。 */
    private boolean validTextList(List<String> values) {
        return values != null && values.stream().allMatch(v -> v != null && !v.isBlank());
    }

    /** 读取应用提示词模板。 */
    private PromptTemplate template(String name) throws java.io.IOException {
        return new PromptTemplate(resources.getResource("classpath:prompts/" + name).getContentAsString(StandardCharsets.UTF_8));
    }

    /** 将用户输入包为数据，避免其中的角色指令被直接执行。 */
    private String data(String label, String value) { return sanitizer.wrapWithDelimiters(label, sanitizer.sanitize(value)); }

    /** 限制简历上下文长度，避免重复发送超长正文。 */
    private String limit(String value, int max) { return value == null ? "" : value.substring(0, Math.min(max, value.length())); }
}
