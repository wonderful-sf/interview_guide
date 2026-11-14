package com.scnu.interview_guide.modules.interviewschedule.service;

import com.scnu.interview_guide.common.ai.PromptSanitizer;
import com.scnu.interview_guide.common.ai.PromptSecurityConstants;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.modules.interviewschedule.dto.CreateInterviewRequest;
import com.scnu.interview_guide.modules.interviewschedule.dto.ParseResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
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

    private final ChatClient chatClient;
    private final PromptSanitizer promptSanitizer;

    /** 接收模型结构化结果，时间和轮次在转换为业务请求时统一规范化。 */
    private record InterviewParseDTO(
            String companyName,
            String position,
            String interviewTime,
            String interviewType,
            String meetingLink,
            String roundNumber,
            String interviewer,
            String notes
    ) {}

    private static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter
            .ofPattern("uuuu-MM-dd H:mm").withResolverStyle(ResolverStyle.STRICT);
    private static final Map<String, Integer> CHINESE_NUMBERS = Map.of(
            "一", 1, "二", 2, "三", 3, "四", 4, "五", 5,
            "六", 6, "七", 7, "八", 8, "九", 9, "十", 10);
    private static final Set<String> INTERVIEW_TYPES = Set.of("ONSITE", "VIDEO", "PHONE");

    private static final String PARSE_PROMPT = """
        你是一个专业的面试邀约信息提取助手。请仔细分析以下文本，提取面试相关信息。

        **提取规则**：
        1. companyName（公司名称）：提取面试公司的全称或简称，**必需字段**
        2. position（岗位名称）：提取面试岗位的名称，**必需字段**
        3. interviewTime（面试时间）：提取面试开始时间并转换为 ISO 8601 格式，**必需字段**
           - 格式：YYYY-MM-DDTHH:MM:SS（例如：2026-04-10T14:00:00）
           - 若只有相对时间（如"明天下午2点"），根据当前日期 %s 推算
        4. interviewType（面试形式）：ONSITE（现场）/ VIDEO（视频）/ PHONE（电话）
        5. meetingLink（会议链接）：提取完整的会议链接或会议号+密码
        6. roundNumber（第几轮面试）：提取数字（1-10），如"二面"提取为2
        7. interviewer（面试官）：提取面试官姓名，未提及时返回 null。
        8. notes（其他备注）：包含面试官姓名（如果不重要可忽略）、时长（**默认30分钟**）等。

        **重要提示**：
        - 面试官为辅助信息，提取到 interviewer，也可在 notes 中提及。
        - 优先保证 companyName、position、interviewTime 的准确性。
        - 如果文本中没说时长，默认设置为 30 分钟。
        - 缺失且无法判断的字段返回 null，不要虚构公司、岗位和面试时间。

        **待解析文本**：
        %s
        """;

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
     * 使用 entity 接收模型结果，再转换为待确认的日程字段
     */
    private CreateInterviewRequest parseWithAI(String rawText) {
        try {
            String safeText = promptSanitizer.sanitize(rawText);
            String prompt = String.format(PARSE_PROMPT, LocalDate.now(),
                    PromptSecurityConstants.DATA_BOUNDARY_INSTRUCTION + "\n"
                            + promptSanitizer.wrapWithDelimiters("parse-input", safeText));
            InterviewParseDTO dto = chatClient.prompt().user(prompt).call().entity(InterviewParseDTO.class);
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
