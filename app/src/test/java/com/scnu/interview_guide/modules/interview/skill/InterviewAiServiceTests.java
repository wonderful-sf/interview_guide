package com.scnu.interview_guide.modules.interview.skill;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.modules.interview.dto.InterviewQuestionDTO;
import com.scnu.interview_guide.modules.interview.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Pattern;
import static org.assertj.core.api.Assertions.*;
import static com.scnu.interview_guide.testsupport.PythonAiStub.responses;

class InterviewAiServiceTests {
    private PythonAiClient client(Function<String, String> response) {
        return responses((operation, input) -> response.apply(operation + " " + input));
    }
    private InterviewSkillService skills(PythonAiClient client) throws Exception {
        var service = new InterviewSkillService(client, new DefaultResourceLoader());
        service.loadPresetSkills();
        return service;
    }
    private AnswerEvaluationService evaluator(PythonAiClient client, int batchSize) throws Exception {
        var properties = new InterviewEvaluationProperties(); properties.setBatchSize(batchSize);
        return new AnswerEvaluationService(client, skills(client), properties);
    }
    private String batch(String indexes) {
        return "{\"overallFeedback\":\"批次反馈\",\"strengths\":[],\"improvements\":[],\"questionEvaluations\":[" + indexes + "]}";
    }
    private String evaluation(int index, int score) {
        return "{\"questionIndex\":" + index + ",\"score\":" + score + ",\"feedback\":\"具体反馈\",\"referenceAnswer\":\"参考答案\",\"keyPoints\":[\"原子性\"]}";
    }
    @Test void missingDuplicateUnexpectedIndexesInvalidScoresAndNullListItemsFail() throws Exception {
        var question = List.of(InterviewQuestionDTO.create(0, "事务？", "MYSQL", "MySQL").withAnswer("回答"));
        for (String output : List.of(batch(""), batch(evaluation(1, 80)), batch(evaluation(0, 80) + "," + evaluation(0, 80)),
                batch(evaluation(0, 101)), batch(evaluation(0, 80)).replace("[\"原子性\"]", "[null]"), "not-json")) {
            assertThatThrownBy(() -> evaluator(client(p -> output), 6).evaluateInterview("test", "", question, "java-backend"))
                    .isInstanceOf(BusinessException.class);
        }
    }
    @Test void followUpsStayWithParentsAndSummaryFailurePreservesValidatedBatches() throws Exception {
        var prompts = new ArrayList<String>();
        PythonAiClient client = client(prompt -> {
            prompts.add(prompt);
            if (!prompt.startsWith("interview-evaluation ")) throw new IllegalStateException("summary failed");
            var indexes = new LinkedHashSet<Integer>(); var matcher = Pattern.compile("questionIndex=(\\d+)").matcher(prompt);
            while (matcher.find()) indexes.add(Integer.parseInt(matcher.group(1)));
            return batch(indexes.stream().map(i -> evaluation(i, 80)).collect(java.util.stream.Collectors.joining(",")));
        });
        var questions = List.of(InterviewQuestionDTO.create(0, "主问题", "MYSQL", "MySQL").withAnswer("有效答案"),
                InterviewQuestionDTO.create(1, "追问", "MYSQL", "MySQL", null, true, 0).withAnswer("更深入的答案"),
                InterviewQuestionDTO.create(2, "另一个主问题", "JAVA", "Java"));
        var report = evaluator(client, 1).evaluateInterview("test", "", questions, "java-backend");
        assertThat(prompts).hasSize(3);
        assertThat(prompts.get(0)).contains("questionIndex=0", "questionIndex=1").doesNotContain("questionIndex=2");
        assertThat(prompts.get(1)).contains("questionIndex=2").doesNotContain("questionIndex=0");
        assertThat(report.overallScore()).isEqualTo(53);
        assertThat(report.questionDetails().get(2).score()).isZero();
        assertThat(report.overallFeedback()).contains("批次反馈");
    }
    @Test void resumeAndDirectionRequestsRunConcurrentlyAndMergeFollowUpIndexes() throws Exception {
        var entered = new CountDownLatch(2); var calls = new AtomicInteger();
        PythonAiClient client = responses((operation, input) -> {
            calls.incrementAndGet(); entered.countDown();
            try { if (!entered.await(3, TimeUnit.SECONDS)) throw new AssertionError("出题没有并发执行"); }
            catch (InterruptedException e) { throw new IllegalStateException(e); }
            assertThat(input.get("persona").toString()).contains("Skill Persona").doesNotContain("<data-boundary-");
            if ("resume".equals(input.get("source"))) {
                assertThat(input.get("resumeText")).isEqualTo("候选人简历");
            }
            return "{\"questions\":[{\"question\":\"事务问题\",\"type\":\"MYSQL\",\"category\":\"MySQL\",\"topicSummary\":\"事务\",\"followUps\":[\"追问1\",\"追问2\"]}]}";
        });
        var service = new InterviewQuestionService(skills(client), new InterviewQuestionProperties(), client);
        try {
            var result = service.generateQuestionsBySkill("java-backend", "mid", "候选人简历", 3, List.of(), null, null);
            assertThat(calls).hasValue(2);
            assertThat(result).extracting(InterviewQuestionDTO::questionIndex).containsExactly(0, 1, 2, 3);
            assertThat(result.get(1).parentQuestionIndex()).isZero();
            assertThat(result.get(3).parentQuestionIndex()).isEqualTo(2);
        } finally { service.destroy(); }
    }
    @Test void invalidCustomCategoriesAreRejectedAndMissingPriorityUsesNormal() throws Exception {
        var skills = skills(client(p -> "{}"));
        var valid = new InterviewSkillService.CategoryDTO("MYSQL", "MySQL", null, "../../secret", true);
        var skill = skills.buildCustomSkill(List.of(valid, valid), "职位要求");
        assertThat(skill.categories()).hasSize(1);
        assertThat(skill.categories().getFirst().priority()).isEqualTo("NORMAL");
        assertThat(skill.categories().getFirst().ref()).isEqualTo("mysql.md");
        assertThatThrownBy(() -> skills.buildCustomSkill(Arrays.asList((InterviewSkillService.CategoryDTO)null), ""))
                .isInstanceOf(BusinessException.class);
    }

    @Test void modelFailureAndEmptyQuestionsFailWithoutGeneratingSubstitutes() throws Exception {
        for (String output : List.of("{\"questions\":[]}", "{\"questions\":null}",
                "{\"questions\":[null,{\"question\":\" \"}]}", "invalid-json")) {
            var calls = new AtomicInteger();
            var client = client(prompt -> { calls.incrementAndGet(); return output; });
            var service = new InterviewQuestionService(skills(client), new InterviewQuestionProperties(), client);
            try {
                assertThatThrownBy(() -> service.generateQuestionsBySkill(
                        "java-backend", "mid", "", 3, List.of(), null, null))
                        .isInstanceOfSatisfying(BusinessException.class, error ->
                                assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERVIEW_QUESTION_GENERATION_FAILED));
                assertThat(calls).hasValue(1);
            } finally { service.destroy(); }
        }
    }

    @Test void eitherParallelBatchFailureFailsTheWholeRequest() throws Exception {
        for (String failingSource : List.of("resume", "skill")) {
            var calls = new AtomicInteger();
            var client = responses((operation, input) -> {
                calls.incrementAndGet();
                if (failingSource.equals(input.get("source"))) throw new IllegalStateException("模型不可用");
                return "{\"questions\":[{\"question\":\"事务问题\",\"type\":\"MYSQL\",\"category\":\"MySQL\",\"followUps\":[]}]}";
            });
            var service = new InterviewQuestionService(skills(client), new InterviewQuestionProperties(), client);
            try {
                assertThatThrownBy(() -> service.generateQuestionsBySkill(
                        "java-backend", "mid", "候选人原始简历", 3, List.of(), null, null))
                        .isInstanceOfSatisfying(BusinessException.class, error ->
                                assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERVIEW_QUESTION_GENERATION_FAILED));
            } finally { service.destroy(); }
            assertThat(calls.get()).isBetween(1, 2);
        }
    }
}


