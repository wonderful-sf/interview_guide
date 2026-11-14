package com.scnu.interview_guide.modules.interviewschedule;

import com.scnu.interview_guide.common.ai.PromptSanitizer;
import com.scnu.interview_guide.common.exception.GlobalExceptionHandler;
import com.scnu.interview_guide.modules.interviewschedule.service.InterviewParseService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InterviewParseControllerTests {

    private MockMvc mvc;
    private String modelReply;

    @BeforeEach
    void setUp() {
        modelReply = "{}";
        ChatModel model = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage(modelReply))));
        InterviewParseService parser = new InterviewParseService(ChatClient.builder(model).build(),
                JsonMapper.builder().build(), new PromptSanitizer());
        // 不提供日程持久化服务，确保解析路径可以独立工作，不触发创建。
        mvc = MockMvcBuilders.standaloneSetup(new InterviewScheduleController(null, parser))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void parseReturnsExistingResultEnvelopeAndDoesNotCreateSchedule() throws Exception {
        modelReply = """
                {"companyName":"测试公司","position":"Java开发","interviewTime":"2026-12-01T14:00:00","roundNumber":2}
                """;
        mvc.perform(post("/api/interview-schedule/parse").contentType(MediaType.APPLICATION_JSON).content("""
                {"rawText":"公司：测试公司 岗位：Java开发 时间：2026-12-01 14:00 第二轮"}
                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.success").value(true))
                .andExpect(jsonPath("$.data.parseMethod").value("ai"))
                .andExpect(jsonPath("$.data.data.companyName").value("测试公司"))
                .andExpect(jsonPath("$.data.data.interviewTime").value("2026-12-01T14:00:00"))
                .andExpect(jsonPath("$.data.data.roundNumber").value(2));
    }

    @Test
    void blankInputUsesExistingValidationError() throws Exception {
        mvc.perform(post("/api/interview-schedule/parse").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rawText\":\" \"}"))
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("文本不能为空"));
    }

    @Test
    void parseFailureIsAResultInsteadOfUncaughtServerError() throws Exception {
        mvc.perform(post("/api/interview-schedule/parse").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rawText\":\"无法提取的邀约\"}"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.success").value(false))
                .andExpect(jsonPath("$.data.data").isEmpty())
                .andExpect(jsonPath("$.data.parseMethod").value("none"));
    }
}
