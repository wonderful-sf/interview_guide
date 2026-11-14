package com.scnu.interview_guide;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "app.resume.analysis.enabled=false", "app.interview.evaluation.enabled=false",
        "app.ai.api-key=test-ai-key",
        "app.ai.model=test-model",
        "app.embedding.enabled=true",
        "app.embedding.base-url=http://127.0.0.1:1/compatible-mode/v1",
        "app.embedding.api-key=test-embedding-key",
        "app.embedding.model=test-embedding",
        "app.storage.access-key=test-access",
        "app.storage.secret-key=test-secret"
})
class InterviewGuideApplicationTests {

    @Test
    void contextLoads() {
    }

}
