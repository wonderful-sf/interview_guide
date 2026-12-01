package com.scnu.interview_guide.modules.interviewschedule.service;

import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.modules.interviewschedule.dto.CreateInterviewRequest;
import com.scnu.interview_guide.modules.interviewschedule.dto.InterviewParseDTO;
import com.scnu.interview_guide.modules.interviewschedule.dto.ParseResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.Map;

/**
 * 面试邀约解析服务，提取日程信息
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InterviewParseService {

    private final PythonAiClient pythonAi;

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
            InterviewParseDTO dto = pythonAi.generate("interview-invite",
                    Map.of("referenceDate", LocalDate.now().toString(), "inviteText", rawText),
                    InterviewParseDTO.class);
            if (dto == null) {
                log.warn("AI 解析返回内容为空");
                return null;
            }

            CreateInterviewRequest request = new CreateInterviewRequest();
            request.setCompanyName(trim(dto.companyName()));
            request.setPosition(trim(dto.position()));
            request.setInterviewTime(dto.interviewTime());
            request.setInterviewType(trim(dto.interviewType()));
            request.setMeetingLink(trim(dto.meetingLink()));
            if (dto.roundNumber() != null) request.setRoundNumber(dto.roundNumber());
            request.setInterviewer(trim(dto.interviewer()));
            request.setNotes(trim(dto.notes()));
            return request;
        } catch (RuntimeException error) {
            // 上游调用和 JSON 转换失败属于解析失败，按原协议返回 success=false。
            log.error("AI 邀约解析失败", error);
            return null;
        }
    }

    /**
     * 清理模型文本字段的首尾空白，保留缺失字段的 null
     */
    private String trim(String value) {
        return value == null ? null : value.trim();
    }

    /** 确认上游返回了创建日程所需的字段。 */
    private boolean isValidResult(CreateInterviewRequest request) {
        return request != null
                && request.getCompanyName() != null && !request.getCompanyName().isBlank()
                && request.getPosition() != null && !request.getPosition().isBlank()
                && request.getInterviewTime() != null;
    }
}
