package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.common.exception.*;
import com.scnu.interview_guide.infrastructure.file.*;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import com.scnu.interview_guide.modules.knowledgebase.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class KnowledgeBaseUploadServiceTests {
    private final FileStorageService storage = mock(FileStorageService.class);
    private final KnowledgeBasePersistenceService persistence = mock(KnowledgeBasePersistenceService.class);
    private final KnowledgeBaseVectorEnqueueService enqueue = mock(KnowledgeBaseVectorEnqueueService.class);
    private final KnowledgeBaseUploadService service = new KnowledgeBaseUploadService(new FileValidationService(),
            new FileHashService(), new KnowledgeBaseParseService(new ContentTypeDetectionService(),
            new DocumentParseService(new TextCleaningService())), storage, persistence, new KnowledgeBaseUploadLimiter(2), enqueue);
    private final MockMultipartFile file = new MockMultipartFile("file", "Java笔记.md", "text/plain",
            "# Java\n事务保证数据一致性".getBytes(StandardCharsets.UTF_8));

    @BeforeEach void setup() {
        when(persistence.findByHash(anyString())).thenReturn(Optional.empty());
        when(storage.uploadKnowledgeBase(any())).thenReturn("knowledgebase/new.md");
        when(storage.getFileUrl(anyString())).thenReturn("http://storage/test/new.md");
    }

    @Test void savesParsedTextWithoutQueueAndKeepsNestedResponse() {
        when(persistence.save(any())).thenAnswer(call -> {
            KnowledgeBaseEntity entity = call.getArgument(0);
            assertThat(entity.getDocumentText()).contains("事务保证数据一致性");
            assertThat(entity.getName()).isEqualTo("Java笔记");
            assertThat(entity.getCategory()).isEqualTo("Java");
            assertThat(entity.getContentType()).isEqualTo("text/x-web-markdown");
            entity.setId(1L); entity.setVectorStatus("NOT_INDEXED");
            return entity;
        });
        var result = service.uploadKnowledgeBase(file, " ", " Java ");
        assertThat(result).containsEntry("enqueueAccepted", false).containsEntry("duplicate", false);
        assertThat(((java.util.Map<?, ?>) result.get("knowledgeBase")).get("vectorStatus")).isEqualTo("NOT_INDEXED");
        assertThat(result.get("storage")).isInstanceOf(java.util.Map.class);
    }

    @Test void duplicateDoesNotParseUploadOrOverwriteMetadata() {
        var entity = existing();
        when(persistence.findByHash(anyString())).thenReturn(Optional.of(entity));
        when(persistence.handleDuplicate(1L)).thenReturn(entity);
        assertThat(service.uploadKnowledgeBase(file, "新名字", "其他分类")).containsEntry("duplicate", true);
        verifyNoInteractions(storage);
        verify(persistence, never()).save(any());
    }

    @Test void rejectsEmptyOversizeUnsupportedAndEmptyTextBeforeStorage() {
        MockMultipartFile large = new MockMultipartFile("file", "large.txt", "text/plain", new byte[]{1}) {
            @Override public long getSize() { return 50L * 1024 * 1024 + 1; }
        };
        var invalid = java.util.List.of(new MockMultipartFile("file", "empty.txt", "text/plain", new byte[0]),
                large, new MockMultipartFile("file", "fake.pdf", "application/pdf", "<html><body>html</body></html>".getBytes()),
                new MockMultipartFile("file", "blank.txt", "text/plain", "   \n\t  ".getBytes()));
        for (var item : invalid) {
            assertThatThrownBy(() -> service.uploadKnowledgeBase(item, null, null)).isInstanceOf(BusinessException.class);
        }
        assertThatThrownBy(() -> service.uploadKnowledgeBase(file, null, "x".repeat(101)))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(storage);
        verify(persistence, never()).save(any());
    }

    @Test void failedSaveCompensatesOnlyNewObjectAndPreservesOriginalFailure() {
        RuntimeException failure = new IllegalStateException("test DB unavailable");
        when(persistence.save(any())).thenThrow(failure);
        doThrow(new IllegalStateException("test cleanup unavailable")).when(storage).deleteKnowledgeBase(anyString());
        assertThatThrownBy(() -> service.uploadKnowledgeBase(file, null, null)).isSameAs(failure);
        assertThat(failure.getSuppressed()).hasSize(1);
        verify(storage).deleteKnowledgeBase("knowledgebase/new.md");
    }

    @Test void concurrentUniqueConflictReturnsWinnerAndCleansLosingObject() {
        var winner = existing();
        when(persistence.findByHash(anyString())).thenReturn(Optional.empty(), Optional.of(winner));
        when(persistence.save(any())).thenThrow(new DuplicateKeyException("unique hash"));
        when(persistence.handleDuplicate(1L)).thenReturn(winner);
        assertThat(service.uploadKnowledgeBase(file, null, null)).containsEntry("duplicate", true);
        verify(storage).deleteKnowledgeBase("knowledgebase/new.md");
    }

    @Test void queueFailureAfterSaveKeepsOriginalObjectAndReturnsFailedStatus() {
        when(persistence.save(any())).thenAnswer(call -> {
            KnowledgeBaseEntity entity = call.getArgument(0);
            entity.setId(1L); entity.setVectorStatus("NOT_INDEXED"); return entity;
        });
        when(enqueue.enqueueUpload(1L)).thenReturn(false);
        doAnswer(call -> {
            ((KnowledgeBaseEntity) call.getArgument(0)).setVectorStatus("FAILED"); return null;
        }).when(persistence).refreshVectorStatus(any());
        var result = service.uploadKnowledgeBase(file, null, null);
        assertThat(result).containsEntry("enqueueAccepted", false);
        assertThat(((java.util.Map<?, ?>) result.get("knowledgeBase")).get("vectorStatus")).isEqualTo("FAILED");
        verify(storage, never()).deleteKnowledgeBase(anyString());
    }

    private KnowledgeBaseEntity existing() {
        var entity = new KnowledgeBaseEntity(); entity.setId(1L); entity.setName("已保存名字");
        entity.setFileSize(file.getSize()); entity.setStorageKey("knowledgebase/winner.md");
        entity.setStorageUrl("http://storage/winner.md"); entity.setVectorStatus("NOT_INDEXED"); entity.setTextLength(10);
        return entity;
    }
}
