package com.scnu.interview_guide.common.config;

import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class VectorStoreConfigTests {
    @Test
    void disabledEmbeddingDoesNotRequireDatabaseOrModel() {
        new ApplicationContextRunner().withUserConfiguration(VectorStoreConfig.class)
                .withPropertyValues("app.embedding.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean("vectorStore");
                });
    }

    @Test
    void mismatchedDimensionsFailBeforeDatabaseOrModelAccess() {
        var properties = new EmbeddingConfigProperties();
        properties.setDimensions(512);
        var jdbc = mock(JdbcTemplate.class);
        var model = mock(EmbeddingModel.class);
        assertThatThrownBy(() -> new VectorStoreConfig().vectorStore(jdbc, model, properties))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("1024");
        verifyNoInteractions(jdbc, model);
    }
}
