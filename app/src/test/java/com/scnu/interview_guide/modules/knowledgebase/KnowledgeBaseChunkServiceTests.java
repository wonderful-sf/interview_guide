package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseChunkProperties;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseChunkService;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KnowledgeBaseChunkServiceTests {

    @Test
    void shortDocumentKeepsTextAndSourceWithoutMutatingEntity() {
        var entity = document("Java事务具有原子性、一致性、隔离性和持久性。");
        var chunks = new KnowledgeBaseChunkService(new KnowledgeBaseChunkProperties()).split(entity);

        assertThat(chunks).hasSize(1);
        assertThat(chunks.getFirst().getText()).isEqualTo(entity.getDocumentText());
        assertThat(chunks.getFirst().getMetadata())
                .containsEntry("source_kb_id", "42")
                .containsEntry("source_name", "Java笔记")
                .containsEntry("source_filename", "Java笔记.md")
                .containsEntry("chunk_strategy", "token-v1")
                .containsEntry("chunk_index", 0)
                .containsEntry("total_chunks", 1);
        assertThat(chunks.getFirst().getMetadata().get("parent_document_id")).isNotNull();
        assertThat(entity.getVectorStatus()).isEqualTo("NOT_INDEXED");
        assertThat(entity.getChunkCount()).isZero();
    }

    @Test
    void longChineseDocumentRetainsAllSentencesAndIndependentMetadata() {
        // 每句远短于800 token且有中文句末标点，覆盖框架的标点切分路径。
        String text = "Java事务保证数据一致性。Redis缓存提高查询效率；数据库索引加速检索！".repeat(120);
        var service = new KnowledgeBaseChunkService(new KnowledgeBaseChunkProperties());
        var entity = document(text);
        var chunks = service.split(entity);

        assertThat(chunks.size()).isGreaterThan(1);
        assertThat(String.join("", chunks.stream().map(Document::getText).toList())).isEqualTo(text);
        assertThat(chunks.stream().map(Document::getId).distinct().count()).isEqualTo(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            assertThat(chunks.get(i).getMetadata())
                    .containsEntry("source_kb_id", "42")
                    .containsEntry("chunk_index", i)
                    .containsEntry("total_chunks", chunks.size());
            assertThat(chunks.get(i).getText()).isNotBlank();
        }
        chunks.getFirst().getMetadata().put("test_only", "first");
        assertThat(chunks.getLast().getMetadata()).doesNotContainKey("test_only");
        assertThat(service.split(entity).getFirst().getId()).isNotEqualTo(chunks.getFirst().getId());
    }

    @Test
    void usesChinesePunctuationWhenBoundaryPassesCharacterThreshold() {
        var settings = new KnowledgeBaseChunkProperties();
        settings.setChunkSize(25);
        settings.setMinChunkSizeChars(1);
        settings.setMinChunkLengthToEmbed(0);
        String firstSentence = "Java事务保证一致性。";
        var chunks = new KnowledgeBaseChunkService(settings)
                .split(document(firstSentence + "数据库索引优化查询效率以及后续的服务性能".repeat(6)));

        assertThat(chunks.size()).isGreaterThan(1);
        assertThat(chunks.getFirst().getText()).isEqualTo(firstSentence);
    }

    @Test
    void characterLengthMustBeStrictlyGreaterThanConfiguredMinimum() {
        var service = new KnowledgeBaseChunkService(new KnowledgeBaseChunkProperties());
        assertThat(service.split(document("12345"))).isEmpty();
        assertThat(service.split(document("123456"))).hasSize(1);
    }

    @Test
    void reachingIterationLimitKeepsRemainingTextAsOneTailChunk() {
        var settings = new KnowledgeBaseChunkProperties();
        settings.setChunkSize(10);
        settings.setMinChunkSizeChars(1);
        settings.setMinChunkLengthToEmbed(0);
        settings.setMaxNumChunks(1);
        String text = "alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu ".repeat(20).trim();
        var chunks = new KnowledgeBaseChunkService(settings).split(document(text));

        assertThat(chunks).hasSize(2);
        assertThat(String.join(" ", chunks.stream().map(Document::getText).toList())).isEqualTo(text);
        assertThat(chunks.getLast().getText().length()).isGreaterThan(chunks.getFirst().getText().length());
    }

    @Test
    void missingOptionalSourceNamesDoNotIntroduceNullMetadata() {
        var entity = document("Java事务保证数据一致性。");
        entity.setName(null);
        entity.setOriginalFilename(null);
        assertThat(new KnowledgeBaseChunkService(new KnowledgeBaseChunkProperties()).split(entity)
                .getFirst().getMetadata())
                .containsEntry("source_name", "").containsEntry("source_filename", "");
    }

    @Test
    void rejectsUnsavedDocumentAndEmptyBody() {
        var service = new KnowledgeBaseChunkService(new KnowledgeBaseChunkProperties());
        assertThatThrownBy(() -> service.split(null)).isInstanceOf(IllegalArgumentException.class);
        var entity = document("Java事务保证数据一致性。");
        entity.setId(null);
        assertThatThrownBy(() -> service.split(entity)).isInstanceOf(IllegalArgumentException.class);
        entity.setId(-1L);
        assertThatThrownBy(() -> service.split(entity)).isInstanceOf(IllegalArgumentException.class);
        entity.setId(42L);
        entity.setDocumentText(" \n ");
        assertThatThrownBy(() -> service.split(entity)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void springBindsParametersAndRejectsInvalidSettings() {
        var runner = new ApplicationContextRunner()
                .withUserConfiguration(TestConfig.class);
        runner.withPropertyValues("app.knowledge-base.chunk.chunk-size=40",
                        "app.knowledge-base.chunk.min-chunk-size-chars=1",
                        "app.knowledge-base.chunk.strategy-version=token-test",
                        "app.knowledge-base.chunk.punctuation-marks[0]=。",
                        "app.knowledge-base.chunk.punctuation-marks[1]=\\n")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var chunks = context.getBean(KnowledgeBaseChunkService.class)
                            .split(document("Java事务保证数据一致性。".repeat(100)));
                    assertThat(chunks.size()).isGreaterThan(1);
                    assertThat(chunks.getFirst().getMetadata()).containsEntry("chunk_strategy", "token-test");
                    assertThat(context.getBean(KnowledgeBaseChunkProperties.class).getPunctuationMarks())
                            .isEqualTo(List.of("。", "\\n"));
                });
        runner.withPropertyValues("app.knowledge-base.chunk.chunk-size=0")
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("app.knowledge-base.chunk.punctuation-marks[0]=invalid")
                .run(context -> assertThat(context).hasFailed());
    }

    private static KnowledgeBaseEntity document(String text) {
        var entity = new KnowledgeBaseEntity();
        entity.setId(42L);
        entity.setName("Java笔记");
        entity.setOriginalFilename("Java笔记.md");
        entity.setDocumentText(text);
        entity.setVectorStatus("NOT_INDEXED");
        entity.setChunkCount(0);
        return entity;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(KnowledgeBaseChunkProperties.class)
    @Import(KnowledgeBaseChunkService.class)
    static class TestConfig { }
}
