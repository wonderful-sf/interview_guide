package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.infrastructure.file.KnowledgeBaseUploadLimiter;
import org.junit.jupiter.api.Test;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

class KnowledgeBaseUploadLimiterTests {
    @Test void rejectsBusyUploadsAndReleasesPermitAfterFailure() throws Exception {
        var limiter = new KnowledgeBaseUploadLimiter(1);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var running = executor.submit(() -> limiter.execute(() -> {
                entered.countDown();
                try { if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout"); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                throw new IllegalStateException("test parse failure");
            }));
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> limiter.execute(() -> "overflow")).isInstanceOf(BusinessException.class);
            } finally { release.countDown(); }
            assertThatThrownBy(running::get).isInstanceOf(ExecutionException.class);
        }
        assertThat(limiter.execute(() -> "next upload")).isEqualTo("next upload");
    }
}
