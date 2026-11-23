package com.scnu.interview_guide.modules.resume.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.infrastructure.ai.PythonAiProperties;
import com.scnu.interview_guide.infrastructure.ai.ResumeAnalysisResult;
import com.scnu.interview_guide.modules.llmprovider.service.LlmProviderConfigService;
import com.scnu.interview_guide.modules.resume.dto.ResumeAnalysisResponse;
import com.scnu.interview_guide.modules.resume.dto.ResumeAnalysisResponse.ScoreDetail;
import com.scnu.interview_guide.modules.resume.dto.ResumeAnalysisResponse.Suggestion;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 简历评分服务
 * 调用选定的评分实现，校验结果并转换为业务报告。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResumeGradingService {

    private final ChatClient chatClient;
    private final ResourceLoader resourceLoader;
    private final PythonAiProperties pythonProperties;
    private final PythonAiClient pythonAi;
    private final LlmProviderConfigService providers;

    /**
     * 分析简历并返回评分和建议
     *
     * @param resumeText 简历文本内容
     * @param attemptId 当前执行标识
     * @return 分析结果
     */
    public ResumeAnalysisResponse analyzeResume(String resumeText, String attemptId) {
        if (resumeText == null || resumeText.isBlank()) {
            throw new BusinessException(ErrorCode.RESUME_PARSE_FAILED, "简历正文为空");
        }
        log.info("开始分析简历，文本长度: {} 字符", resumeText.length());

        try {
            ResumeAnalysisResult dto = pythonProperties.isResumeAnalysisEnabled()
                    ? pythonAi.analyzeResume(resumeText, attemptId, providers.defaultChatConnection())
                    : gradeWithSpringAi(resumeText);
            validateAnalysis(dto);
            log.info("简历分析完成，总分: {}", dto.overallScore());

            // 转换为业务对象
            return convertToResponse(dto, resumeText);

        } catch (Exception e) {
            log.error("简历分析失败: {}, causes={}", ErrorLogSanitizer.summarize(e),
                    ErrorLogSanitizer.causeTypes(e), ErrorLogSanitizer.forLogging(e));
            throw new BusinessException(ErrorCode.RESUME_ANALYSIS_FAILED, "简历分析失败，请稍后重试");
        }
    }

    /** 迁移期间保留原有 Spring AI 评分入口用于配置回退。 */
    private ResumeAnalysisResult gradeWithSpringAi(String resumeText) {
        var systemPrompt = loadPromptTemplate("classpath:prompts/resume-analysis-system.st").render();
        var userPrompt = loadPromptTemplate("classpath:prompts/resume-analysis-user.st")
                .render(Map.of("resumeText", resumeText));
        return chatClient.prompt()
                .system(systemPrompt)
                .user(userPrompt)
                .call()
                .entity(ResumeAnalysisResult.class);
    }

    /**
     * 加载提示词模板
     */
    private PromptTemplate loadPromptTemplate(String resourcePath) {
        try {
            String content = resourceLoader.getResource(resourcePath)
                .getContentAsString(StandardCharsets.UTF_8);
            return new PromptTemplate(content);
        } catch (IOException e) {
            log.error("加载提示词模板失败: {}", resourcePath, e);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "加载提示词模板失败");
        }
    }

    /**
     * 转换 DTO 为业务对象
     */
    private ResumeAnalysisResponse convertToResponse(ResumeAnalysisResult dto, String originalText) {
        ScoreDetail scoreDetail = new ScoreDetail(
            dto.scoreDetail().contentScore(),
            dto.scoreDetail().structureScore(),
            dto.scoreDetail().skillMatchScore(),
            dto.scoreDetail().expressionScore(),
            dto.scoreDetail().projectScore()
        );

        var suggestions = dto.suggestions().stream()
            .map(s -> new Suggestion(s.category(), s.priority(), s.issue(), s.recommendation()))
            .toList();

        return new ResumeAnalysisResponse(
            dto.overallScore(),
            scoreDetail,
            dto.summary(),
            dto.strengths(),
            suggestions,
            originalText
        );
    }

    /** 校验模型结果，合法零分也可完成，模型异常由消费者执行有限重试。 */
    private void validateAnalysis(ResumeAnalysisResult dto) {
        if (dto == null || dto.scoreDetail() == null || dto.summary() == null || dto.summary().isBlank()
                || dto.strengths() == null || dto.suggestions() == null) {
            throw new IllegalArgumentException("分析结果不完整");
        }
        var score = dto.scoreDetail();
        if (!inRange(dto.overallScore(), 100) || !inRange(score.contentScore(), 15)
                || !inRange(score.structureScore(), 15) || !inRange(score.skillMatchScore(), 20)
                || !inRange(score.expressionScore(), 10) || !inRange(score.projectScore(), 40)) {
            throw new IllegalArgumentException("分析分数超出范围");
        }
    }

    /** 检查评分是否落在当前维度允许的范围内。 */
    private boolean inRange(Integer score, int max) {
        return score != null && score >= 0 && score <= max;
    }
}
