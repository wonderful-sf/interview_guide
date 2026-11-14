package com.scnu.interview_guide.modules.resume.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.modules.resume.dto.ResumeAnalysisResponse;
import com.scnu.interview_guide.modules.resume.dto.ResumeAnalysisResponse.ScoreDetail;
import com.scnu.interview_guide.modules.resume.dto.ResumeAnalysisResponse.Suggestion;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 简历评分服务
 * 使用 Spring AI 调用 LLM 对简历进行评分和建议
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResumeGradingService {

    private final ChatClient chatClient;
    private final ResourceLoader resourceLoader;

    // 内部 DTO 用于接收 AI 响应
    private record ResumeAnalysisResponseDTO(
        int overallScore,
        ScoreDetailDTO scoreDetail,
        String summary,
        List<String> strengths,
        List<SuggestionDTO> suggestions
    ) {}

    private record ScoreDetailDTO(
        int contentScore,
        int structureScore,
        int skillMatchScore,
        int expressionScore,
        int projectScore
    ) {}

    private record SuggestionDTO(
        String category,
        String priority,
        String issue,
        String recommendation
    ) {}

    /**
     * 分析简历并返回评分和建议
     *
     * @param resumeText 简历文本内容
     * @return 分析结果
     */
    public ResumeAnalysisResponse analyzeResume(String resumeText) {
        if (resumeText == null || resumeText.isBlank()) {
            throw new BusinessException(ErrorCode.RESUME_PARSE_FAILED, "简历正文为空");
        }
        log.info("开始分析简历，文本长度: {} 字符", resumeText.length());

        try {
            // 加载提示词模板
            PromptTemplate systemPromptTemplate = loadPromptTemplate("classpath:prompts/resume-analysis-system.st");
            PromptTemplate userPromptTemplate = loadPromptTemplate("classpath:prompts/resume-analysis-user.st");

            // 渲染系统提示词
            String systemPrompt = systemPromptTemplate.render();

            // 渲染用户提示词
            Map<String, Object> variables = new HashMap<>();
            variables.put("resumeText", resumeText);
            String userPrompt = userPromptTemplate.render(variables);

            // 创建输出转换器
            BeanOutputConverter<ResumeAnalysisResponseDTO> outputConverter =
                new BeanOutputConverter<>(ResumeAnalysisResponseDTO.class);

            // 添加格式指令到系统提示词
            String systemPromptWithFormat = systemPrompt + "\n\n" + outputConverter.getFormat();

            // 调用 AI
            log.debug("调用 AI 进行简历分析");
            ResumeAnalysisResponseDTO dto = chatClient.prompt()
                .system(systemPromptWithFormat)
                .user(userPrompt)
                .call()
                .entity(ResumeAnalysisResponseDTO.class);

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
    private ResumeAnalysisResponse convertToResponse(ResumeAnalysisResponseDTO dto, String originalText) {
        ScoreDetail scoreDetail = new ScoreDetail(
            dto.scoreDetail().contentScore(),
            dto.scoreDetail().structureScore(),
            dto.scoreDetail().skillMatchScore(),
            dto.scoreDetail().expressionScore(),
            dto.scoreDetail().projectScore()
        );

        List<Suggestion> suggestions = dto.suggestions().stream()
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
    private void validateAnalysis(ResumeAnalysisResponseDTO dto) {
        if (dto == null || dto.scoreDetail() == null || dto.summary() == null || dto.summary().isBlank()
                || dto.strengths() == null || dto.suggestions() == null) {
            throw new IllegalArgumentException("分析结果不完整");
        }
        ScoreDetailDTO score = dto.scoreDetail();
        if (!inRange(dto.overallScore(), 100) || !inRange(score.contentScore(), 15)
                || !inRange(score.structureScore(), 15) || !inRange(score.skillMatchScore(), 20)
                || !inRange(score.expressionScore(), 10) || !inRange(score.projectScore(), 40)) {
            throw new IllegalArgumentException("分析分数超出范围");
        }
    }

    /** 检查评分是否落在当前维度允许的范围内。 */
    private boolean inRange(int score, int max) {
        return score >= 0 && score <= max;
    }
}
