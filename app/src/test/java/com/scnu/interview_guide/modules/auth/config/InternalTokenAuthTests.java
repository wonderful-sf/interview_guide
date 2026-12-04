package com.scnu.interview_guide.modules.auth.config;

import com.scnu.interview_guide.common.config.JacksonConfig;
import com.scnu.interview_guide.modules.assistant.InternalAssistantToolController;
import com.scnu.interview_guide.modules.assistant.service.HrAssistantToolService;
import com.scnu.interview_guide.modules.assistant.service.InternalAssistantToolService;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.service.AccountService;
import com.scnu.interview_guide.modules.hireucommunication.service.HireUConversationService;
import com.scnu.interview_guide.modules.hireujob.service.HireUJobService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 配置 HIREU_INTERNAL_TOKEN 后，/internal/v1/assistant-tools/** 必须先通过内部令牌校验。
 * 请求来自 127.0.0.1，因此这里验证的正是令牌这一层。
 */
@WebMvcTest(InternalAssistantToolController.class)
@Import({AuthConfig.class, JacksonConfig.class})
@org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
@TestPropertySource(properties = "app.ai-service.internal-token=local-test-internal-token")
class InternalTokenAuthTests {

    @Autowired private MockMvc mvc;
    @MockitoBean private AccountMapper accounts;
    @MockitoBean private AccountService accountService;
    @MockitoBean private InternalAssistantToolService assistantTools;
    @MockitoBean private HrAssistantToolService hrTools;
    @MockitoBean private HireUJobService jobs;
    @MockitoBean private HireUConversationService conversations;

    @Test
    void missingTokenIsRejectedWithForbidden() throws Exception {
        mvc.perform(get("/internal/v1/assistant-tools/jobs")).andExpect(status().isForbidden());
        verifyNoInteractions(assistantTools);
    }

    @Test
    void wrongTokenIsRejectedWithForbidden() throws Exception {
        mvc.perform(get("/internal/v1/assistant-tools/jobs").header("X-Internal-Token", "not-the-token"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(assistantTools);
    }

    @Test
    void correctTokenPassesTheIpWhitelistAndReachesTheTool() throws Exception {
        mvc.perform(get("/internal/v1/assistant-tools/jobs").header("X-Internal-Token", "local-test-internal-token"))
                .andExpect(status().isOk());
    }

    /** .env 里常带首尾空格：配置侧统一 trim 后应与无空格的请求头正常匹配。 */
    @org.junit.jupiter.api.Nested
    @TestPropertySource(properties = "app.ai-service.internal-token=  padded-local-token  ")
    class PaddedConfiguration {
        @Test
        void trimmedConfigurationMatchesAnUnpaddedHeader() throws Exception {
            mvc.perform(get("/internal/v1/assistant-tools/jobs").header("X-Internal-Token", "padded-local-token"))
                    .andExpect(status().isOk());
        }
    }
}
