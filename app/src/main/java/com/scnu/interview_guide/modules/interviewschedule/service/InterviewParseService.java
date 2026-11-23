package com.scnu.interview_guide.modules.interviewschedule.service;

import com.scnu.interview_guide.common.ai.PromptSanitizer;
import com.scnu.interview_guide.common.ai.PromptSecurityConstants;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.modules.interviewschedule.dto.CreateInterviewRequest;
import com.scnu.interview_guide.modules.interviewschedule.dto.InterviewParseDTO;
import com.scnu.interview_guide.modules.interviewschedule.dto.ParseResponse;
import com.scnu.interview_guide.modules.llmprovider.service.LlmProviderConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Map;
import java.util.Set;

/**
 * 面试邀约解析服务，提取日程信息
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InterviewParseService {

    private final PythonAiClient pythonAi;
    private final LlmProviderConfigService providers;
    private final PromptSanitizer promptSanitizer;

    private static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter
            .ofPattern("uuuu-MM-dd H:mm").withResolverStyle(ResolverStyle.STRICT);
    private static final Map<String, Integer> CHINESE_NUMBERS = Map.of(
            "一", 1, "二", 2, "三", 3, "四", 4, "五", 5,
            "六", 6, "七", 7, "八", 8, "九", 9, "十", 10);
    private static final Set<String> INTERVIEW_TYPES = Set.of("ONSITE", "VIDEO", "PHONE");

    /**
     * 使用 AI 提取并校验面试邀约信息，返回待确认字段，不保存日程
     */
    public ParseResponse parse(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return new ParseResponse(false, null, "none", "输入文本为空");
        }

        CreateInterviewRequest result = parseWithAI(rawText);
        if (isValidResult(result)) {
            return new ParseResponse(true, result, "ai", "AI 解析成功");
        }
        return new ParseResponse(false, null, "none", "解析失败，请手动输入");
    }

    /**
     * 接收 Python 的结构化解析结果，再转换为待确认的日程字段
     */
    private CreateInterviewRequest parseWithAI(String rawText) {
        try {
            String safeText = promptSanitizer.sanitize(rawText);
            String boundedText = PromptSecurityConstants.DATA_BOUNDARY_INSTRUCTION + "\n"
                    + promptSanitizer.wrapWithDelimiters("parse-input", safeText);
            InterviewParseDTO dto = pythonAi.generate("interview-invite",
                    Map.of("referenceDate", LocalDate.now().toString(), "inviteText", boundedText),
                    providers.defaultChatConnection(), InterviewParseDTO.class);
            if (dto == null) {
                log.warn("AI 解析返回内容为空");
                return null;
            }

            CreateInterviewRequest request = new CreateInterviewRequest();
            request.setCompanyName(trim(dto.companyName()));
            request.setPosition(trim(dto.position()));
            request.setInterviewTime(parseDateTime(dto.interviewTime()));
            request.setInterviewType(trim(dto.interviewType()));
            request.setMeetingLink(trim(dto.meetingLink()));
            if (dto.roundNumber() != null) request.setRoundNumber(parseRoundNumber(dto.roundNumber()));
            request.setInterviewer(trim(dto.interviewer()));
            request.setNotes(trim(dto.notes()));
            return request;
        } catch (RuntimeException error) {
            // 上游调用和 JSON 转换失败属于解析失败，按原协议返回 success=false。
            log.error("AI 邀约解析失败: {}", ErrorLogSanitizer.summarize(error),
                    ErrorLogSanitizer.forLogging(error));
            return null;
        }
    }

    /**
     * 清理模型文本字段的首尾空白，保留缺失字段的 null
     */
    private String trim(String value) {
        return value == null ? null : value.trim();
    }

    /**
     * 解析 ISO 时间或平台常见日期格式，非法日期交由后续必填校验判定失败
     */
    private LocalDateTime parseDateTime(String value) {
        if (value == null || value.isBlank()) return null;
        String normalized = value.trim().replace('/', '-');
        try {
            if (normalized.contains("T")) return LocalDateTime.parse(normalized);
            return LocalDateTime.parse(normalized.replaceAll("\\s+", " "), DATE_TIME_FORMATTER);
        } catch (DateTimeParseException error) {
            return null;
        }
    }

    /**
     * 将中文或数字轮次转换为 1 到 10，无法识别时沿用默认第一轮
     */
    private int parseRoundNumber(String value) {
        Integer chinese = CHINESE_NUMBERS.get(value.trim());
        if (chinese != null) return chinese;
        try {
            int round = Integer.parseInt(value.trim());
            return round >= 1 && round <= 10 ? round : 1;
        } catch (NumberFormatException error) {
            return 1;
        }
    }

    /**
     * 确认公司、岗位和时间齐全，且可选面试形式属于现有枚举范围
     */
    private boolean isValidResult(CreateInterviewRequest request) {
        return request != null
                && request.getCompanyName() != null && !request.getCompanyName().isBlank()
                && request.getPosition() != null && !request.getPosition().isBlank()
                && request.getInterviewTime() != null
                && (request.getInterviewType() == null || INTERVIEW_TYPES.contains(request.getInterviewType()));
    }
}
