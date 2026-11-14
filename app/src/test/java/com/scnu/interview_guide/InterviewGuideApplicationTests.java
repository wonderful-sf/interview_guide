package com.scnu.interview_guide;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "app.resume.analysis.enabled=false", "app.interview.evaluation.enabled=false",
        "app.ai.api-key=test-ai-key",
        "app.ai.model=test-model",
        "app.storage.access-key=test-access",
        "app.storage.secret-key=test-secret"
})
class InterviewGuideApplicationTests {

    @Test
    void contextLoads() {
    }

}
