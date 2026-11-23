package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient.SplitRequest;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseChunkProperties;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseChunkService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class KnowledgeBaseChunkServiceTests {
    private final PythonAiClient pythonAi = mock(PythonAiClient.class);

    @Test
    void passesDocumentAndCustomChunkSettingsWithoutMutatingEntity() {
        var properties = new KnowledgeBaseChunkProperties();
        properties.setChunkSize(40);
        properties.setStrategyVersion("token-test");
        var document = document("Java事务保证数据一致性。");
        new KnowledgeBaseChunkService(properties, pythonAi).split(document);

        var request = ArgumentCaptor.forClass(SplitRequest.class);
        verify(pythonAi).splitKnowledgeDocument(request.capture());
        assertThat(request.getValue()).isEqualTo(new SplitRequest("42", "", "", document.getDocumentText(),
                40, 350, 5, 10000, true, properties.getPunctuationMarks(), "token-test"));
        assertThat(document.getName()).isNull();
    }

    @Test
    void rejectsUnsavedDocumentAndEmptyBody() {
        var service = new KnowledgeBaseChunkService(new KnowledgeBaseChunkProperties(), pythonAi);
        assertThatThrownBy(() -> service.split(null)).isInstanceOf(IllegalArgumentException.class);
        var document = document("Java事务保证数据一致性。");
        document.setId(null);
        assertThatThrownBy(() -> service.split(document)).isInstanceOf(IllegalArgumentException.class);
        document.setId(-1L);
        assertThatThrownBy(() -> service.split(document)).isInstanceOf(IllegalArgumentException.class);
        document.setId(42L);
        document.setDocumentText(" \n ");
        assertThatThrownBy(() -> service.split(document)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(pythonAi);
    }

    @Test
    void springBindsParametersAndRejectsInvalidSettings() {
        var runner = new ApplicationContextRunner().withUserConfiguration(TestConfig.class);
        runner.withPropertyValues("app.knowledge-base.chunk.chunk-size=40",
                        "app.knowledge-base.chunk.punctuation-marks[0]=。",
                        "app.knowledge-base.chunk.punctuation-marks[1]=\\n")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var properties = context.getBean(KnowledgeBaseChunkProperties.class);
                    assertThat(properties.getChunkSize()).isEqualTo(40);
                    assertThat(properties.getPunctuationMarks()).isEqualTo(List.of("。", "\\n"));
                });
        runner.withPropertyValues("app.knowledge-base.chunk.chunk-size=0")
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("app.knowledge-base.chunk.punctuation-marks[0]=invalid")
                .run(context -> assertThat(context).hasFailed());
    }

    private static KnowledgeBaseEntity document(String text) {
        var document = new KnowledgeBaseEntity();
        document.setId(42L);
        document.setDocumentText(text);
        return document;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(KnowledgeBaseChunkProperties.class)
    static class TestConfig {}
}
