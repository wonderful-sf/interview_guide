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
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 面试邀约解析服务，提取日程信息
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InterviewParseService {

    private final ChatClient chatClient;
    private final ObjectMapper objectMapper;
    private final PromptSanitizer promptSanitizer;

    private static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter
            .ofPattern("uuuu-MM-dd H:mm").withResolverStyle(ResolverStyle.STRICT);
    private static final Map<String, Integer> CHINESE_NUMBERS = Map.of(
            "一", 1, "二", 2, "三", 3, "四", 4, "五", 5,
            "六", 6, "七", 7, "八", 8, "九", 9, "十", 10);
    private static final Set<String> INTERVIEW_TYPES = Set.of("ONSITE", "VIDEO", "PHONE");
    private static final Pattern JSON_BLOCK_PATTERN = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```", Pattern.CASE_INSENSITIVE);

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
        7. notes（其他备注）：包含面试官姓名（如果不重要可忽略）、时长（**默认30分钟**）等。

        **重要提示**：
        - 面试官是谁不重要，只需在 notes 中提及。
        - 优先保证 companyName、position、interviewTime 的准确性。
        - 如果文本中没说时长，默认设置为 30 分钟。

        **待解析文本**：
        %s

        **返回格式**：
        纯 JSON 格式，不要包含```json标记，示例：
        {"companyName":"阿里巴巴","position":"Java工程师","interviewTime":"2026-04-10T14:00:00","interviewType":"VIDEO","meetingLink":"https://meeting.feishu.cn/xxx","roundNumber":2,"interviewer":"张三","notes":"技术面"}
        """;

//    TODO : 实现格式化输出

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
     * 调用单模型客户端，将 AI 返回的 JSON 转换为待确认的日程字段
     */
    private CreateInterviewRequest parseWithAI(String rawText) {
        try {
            String safeText = promptSanitizer.sanitize(rawText);
            String prompt = String.format(PARSE_PROMPT, LocalDate.now(),
                    PromptSecurityConstants.DATA_BOUNDARY_INSTRUCTION + "\n"
                            + promptSanitizer.wrapWithDelimiters("parse-input", safeText));
            String content = chatClient.prompt().user(prompt).call().content();
            if (content == null || content.isBlank()) {
                log.warn("AI 解析返回内容为空");
                return null;
            }

            String json = content.trim();
            Matcher block = JSON_BLOCK_PATTERN.matcher(json);
            if (block.find()) json = block.group(1).trim();
            Map<String, Object> fields = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
            if (fields == null || fields.isEmpty()) return null;

            CreateInterviewRequest request = new CreateInterviewRequest();
            request.setCompanyName(textField(fields, "companyName"));
            request.setPosition(textField(fields, "position"));
            request.setInterviewTime(parseDateTime(textField(fields, "interviewTime")));
            request.setInterviewType(textField(fields, "interviewType"));
            request.setMeetingLink(textField(fields, "meetingLink"));
            Object round = fields.get("roundNumber");
            if (round != null) request.setRoundNumber(parseRoundNumber(round.toString()));
            request.setInterviewer(textField(fields, "interviewer"));
            request.setNotes(textField(fields, "notes"));
            return request;
        } catch (RuntimeException error) {
            // 上游调用和 JSON 转换失败属于解析失败，按原协议返回 success=false。
            log.error("AI 邀约解析失败: {}", ErrorLogSanitizer.summarize(error),
                    ErrorLogSanitizer.forLogging(error));
            return null;
        }
    }

    /**
     * 获取并清理 JSON 字符串字段，避免把对象或数组当作公司、岗位等文本
     */
    private String textField(Map<String, Object> fields, String key) {
        return fields.get(key) instanceof String value ? value.trim() : null;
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
