package com.scnu.interview_guide.common.exception;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.scnu.interview_guide.modules.interviewschedule.dto.CreateInterviewRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.validation.BindException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "app.storage.access-key=test-access",
        "app.storage.secret-key=test-secret"
})
@AutoConfigureMockMvc(addFilters = false) // 本类只验证 MVC 异常映射，角色边界由 HireU 端到端测试覆盖。
@Import(GlobalExceptionHandlerTests.ErrorTestController.class)
class GlobalExceptionHandlerTests {

    @Test
    void originalPutStatusAliasReachesBusinessHandler() throws Exception {
        mockMvc.perform(put("/api/interview-schedule/-1/status").param("status", "PENDING"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(9001));
    }

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("成功请求仍返回业务码 200")
    void success() throws Exception {
        mockMvc.perform(get("/api/interview-schedule"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    @DisplayName("业务异常优先于未知异常兜底，保留 9001 和具体说明")
    void businessException() throws Exception {
        mockMvc.perform(get("/test-errors/business"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(9001))
                .andExpect(jsonPath("$.message").value("面试日程不存在"))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    @DisplayName("JSON 字段校验失败保持参数错误")
    void validationException() throws Exception {
        mockMvc.perform(post("/api/interview-schedule")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message", containsString("公司名称不能为空")));
    }

    @Test
    @DisplayName("非法 JSON 不被兜底成内部错误")
    void invalidJson() throws Exception {
        mockMvc.perform(post("/api/interview-schedule")
                        .contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message", containsString("请求体格式错误")));
    }

    @Test
    @DisplayName("非法状态参数使用具体类型转换处理")
    void typeMismatch() throws Exception {
        mockMvc.perform(get("/api/interview-schedule").param("status", "INVALID"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("参数 status 的类型或格式不正确"));
    }

    @Test
    @DisplayName("参数绑定失败保留字段错误说明")
    void bindException() throws Exception {
        mockMvc.perform(get("/test-errors/binding"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("公司名称不能为空"));
    }

    @Test
    @DisplayName("非法参数异常与未知异常分别返回 400 和 500")
    void illegalArgument() throws Exception {
        mockMvc.perform(get("/test-errors/argument"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("请求参数不合法"));
    }

    @Test
    @DisplayName("SSE 接口在流启动前失败时仍返回 JSON 而非 406 空响应体")
    void sseEndpointFailureStillReturnsJson() throws Exception {
        mockMvc.perform(post("/test-errors/stream")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message", containsString("问题数量不能为空")));

        mockMvc.perform(post("/test-errors/stream-business")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(9001))
                .andExpect(jsonPath("$.message").value("面试日程不存在"));
    }

    @Test
    @DisplayName("非预期 IllegalArgumentException 只返回固定中文提示，不透传内部消息")
    void unexpectedIllegalArgumentDoesNotLeakImplementationDetail() throws Exception {
        mockMvc.perform(get("/test-errors/argument-internal"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("请求参数不合法"));
    }

    @Test
    @DisplayName("不存在的接口返回业务码 404")
    void noResourceFound() throws Exception {
        mockMvc.perform(get("/api/error-code-test-missing-resource"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(404))
                .andExpect(jsonPath("$.message").value("API 接口不存在"));
    }

    @Test
    @DisplayName("请求方法不支持返回业务码 405")
    void methodNotSupported() throws Exception {
        mockMvc.perform(patch("/api/interview-schedule"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(405))
                .andExpect(jsonPath("$.message").value("请求方法不支持：PATCH"));
    }

    @Test
    @DisplayName("未知异常返回通用说明，错误日志保留原始异常链")
    void unknownException() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            mockMvc.perform(get("/test-errors/unknown"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(500))
                    .andExpect(jsonPath("$.message").value("系统繁忙，请稍后重试"))
                    .andExpect(jsonPath("$.data").isEmpty());

            assertThat(appender.list).hasSize(1);
            ILoggingEvent event = appender.list.getFirst();
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage()).isEqualTo("系统异常");
            assertThat(event.getThrowableProxy()).isNotNull();
            assertThat(event.getThrowableProxy().getMessage())
                    .isEqualTo("内部异常详情，不应回传给前端");
            assertThat(event.getThrowableProxy().getCause().getMessage()).isEqualTo("测试根因");
            assertThat(event.getThrowableProxy().getSuppressed()).singleElement()
                    .satisfies(suppressed -> assertThat(suppressed.getMessage()).isEqualTo("测试附带异常"));
            assertThat(event.getThrowableProxy().getStackTraceElementProxyArray())
                    .anySatisfy(frame -> {
                        assertThat(frame.getStackTraceElement().getClassName())
                                .isEqualTo(ErrorTestController.class.getName());
                        assertThat(frame.getStackTraceElement().getMethodName()).isEqualTo("unknown");
                    });
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    // 只通过本测试的 @Import 注册，不在生产代码中添加制造故障的接口。
    @TestComponent
    @RestController
    static class ErrorTestController {

        /** 仅用于 SSE 参数校验失败的请求体。 */
        record StreamRequest(@jakarta.validation.constraints.NotBlank(message = "问题数量不能为空") String question) {}

        @GetMapping("/test-errors/business")
        public void business() {
            throw new BusinessException(
                    ErrorCode.INTERVIEW_SCHEDULE_NOT_FOUND, "面试日程不存在");
        }

        @GetMapping("/test-errors/binding")
        public void binding() throws BindException {
            BindException exception = new BindException(new CreateInterviewRequest(), "request");
            exception.rejectValue("companyName", "NotBlank", "公司名称不能为空");
            throw exception;
        }

        @GetMapping("/test-errors/argument")
        public void argument() {
            throw new IllegalArgumentException("参数不合法");
        }

        @GetMapping("/test-errors/argument-internal")
        public void internalArgument() {
            throw new IllegalArgumentException("内部 SQL 解析失败: relation is not indexed");
        }

        /** 返回 text/event-stream 的接口，模拟 SSE 在流启动前的参数校验失败。 */
        @PostMapping(value = "/test-errors/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
        public org.springframework.http.ResponseEntity<Object> stream(
                @jakarta.validation.Valid @org.springframework.web.bind.annotation.RequestBody StreamRequest request) {
            return org.springframework.http.ResponseEntity.ok("data: ok\n\n");
        }

        /** 同样声明 text/event-stream，验证业务异常也走 JSON 而非冒泡成 406。 */
        @PostMapping(value = "/test-errors/stream-business", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
        public org.springframework.http.ResponseEntity<Object> streamBusiness() {
            throw new BusinessException(ErrorCode.INTERVIEW_SCHEDULE_NOT_FOUND, "面试日程不存在");
        }

        @GetMapping("/test-errors/unknown")
        public void unknown() {
            IllegalStateException exception = new IllegalStateException(
                    "内部异常详情，不应回传给前端",
                    new IllegalArgumentException("测试根因"));
            exception.addSuppressed(new IllegalArgumentException("测试附带异常"));
            throw exception;
        }
    }
}
