package com.scnu.interview_guide.modules.resume.service;

import com.scnu.interview_guide.common.config.AppConfigProperties;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.file.FileStorageService;
import com.scnu.interview_guide.infrastructure.file.FileValidationService;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import com.scnu.interview_guide.modules.resume.listener.AnalyzeStreamProducer;
import com.scnu.interview_guide.common.model.AsyncTaskStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResumeUploadServiceTests {

    private final StubParser parser = new StubParser();
    private final StubStorage storage = new StubStorage();
    private final StubPersistence persistence = new StubPersistence();
    private final StubProducer producer = new StubProducer(persistence);
    private final AppConfigProperties config = new AppConfigProperties();
    private final ResumeUploadService service = new ResumeUploadService(parser, storage, persistence,
            producer, config, new FileValidationService());

    ResumeUploadServiceTests() {
        config.setAllowedTypes(List.of("text/plain"));
    }

    @Test
    @DisplayName("新文件保存解析正文及真实存储信息，返回简历标识且不触发删除")
    void saveNewResume() {
        var result = service.uploadResume(12L, file());

        assertThat(result).containsOnlyKeys("resume", "storage", "enqueueAccepted", "message", "duplicate");
        assertThat(result.get("resume")).isEqualTo(java.util.Map.of("id", 42L, "filename", "简历.txt", "analyzeStatus", "PENDING"));
        assertThat(result.get("storage")).isEqualTo(java.util.Map.of(
                "fileKey", "resumes/new.txt",
                "fileUrl", "http://storage/bucket/resumes/new.txt",
                "resumeId", 42L));
        assertThat(result.get("duplicate")).isEqualTo(false);
        assertThat(result.get("enqueueAccepted")).isEqualTo(true);
        assertThat(result.get("message")).isEqualTo("简历已保存，AI 分析将在后台进行");
        assertThat(producer.sends).isEqualTo(1);
        assertThat(persistence.savedText).isEqualTo("Java 简历正文");
        assertThat(storage.uploads).isEqualTo(1);
        assertThat(storage.deletedKey).isNull();
    }

    @Test
    @DisplayName("重复文件返回已有记录，不重新解析、上传或保存")
    void reuseDuplicate() {
        ResumeEntity existing = resume(7L, "旧文件名.txt", "resumes/existing.txt", "http://existing");
        persistence.existing = Optional.of(existing);
        var result = service.uploadResume(12L, file());

        assertThat(result.get("duplicate")).isEqualTo(true);
        assertThat(result.get("resume")).isEqualTo(java.util.Map.of("id", 7L, "filename", "旧文件名.txt", "analyzeStatus", "PENDING"));
        assertThat(result.get("storage")).isEqualTo(java.util.Map.of(
                "fileKey", "resumes/existing.txt", "fileUrl", "http://existing", "resumeId", 7L));
        assertThat(result.get("enqueueAccepted")).isEqualTo(true);
        assertThat(producer.sends).isZero();
        assertThat(result.get("message")).isEqualTo("检测到重复文件，已返回现有简历");
        assertThat(parser.parses).isZero();
        assertThat(storage.uploads).isZero();
        assertThat(persistence.saves).isZero();
    }

    @Test
    @DisplayName("空文件、超限文件及不支持的真实类型均在去重和存储前拒绝")
    void rejectInvalidFiles() {
        assertBadRequest(new MockMultipartFile("file", new byte[0]));
        assertBadRequest(new MockMultipartFile("file", new byte[]{1}) {
            @Override
            public long getSize() {
                return 10L * 1024 * 1024 + 1;
            }
        });
        parser.contentType = "image/png";
        assertBadRequest(file());
        assertThat(persistence.lookups).isZero();
        assertThat(storage.uploads).isZero();
    }

    @Test
    @DisplayName("没有可提取正文时返回 2002，且不上传和保存")
    void rejectEmptyText() {
        for (String text : new String[]{null, " \n\t"}) {
            parser.text = text;
            assertThatThrownBy(() -> service.uploadResume(12L, file()))
                    .isInstanceOfSatisfying(BusinessException.class,
                            error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.RESUME_PARSE_FAILED));
        }
        assertThat(storage.uploads).isZero();
        assertThat(persistence.saves).isZero();
    }

    @Test
    @DisplayName("上传失败时保留存储异常，不保存数据库或删除其他文件")
    void uploadFailureStopsPersistence() {
        storage.uploadError = new BusinessException(ErrorCode.STORAGE_UPLOAD_FAILED, "文件存储失败");
        assertThatThrownBy(() -> service.uploadResume(12L, file())).isSameAs(storage.uploadError);
        assertThat(persistence.saves).isZero();
        assertThat(storage.deletedKey).isNull();
    }

    @Test
    @DisplayName("数据库保存失败时只删除本次新文件，并继续抛出原异常")
    void compensateSaveFailure() {
        persistence.saveError = new BusinessException(ErrorCode.RESUME_UPLOAD_FAILED, "保存简历失败");
        assertThatThrownBy(() -> service.uploadResume(12L, file())).isSameAs(persistence.saveError);
        assertThat(storage.deletedKey).isEqualTo("resumes/new.txt");
    }

    @Test
    @DisplayName("补偿删除也失败时仍抛出保存异常，附带清理异常供追踪")
    void preserveSaveFailureWhenCleanupFails() {
        persistence.saveError = new BusinessException(ErrorCode.RESUME_UPLOAD_FAILED, "保存简历失败");
        storage.deleteError = new BusinessException(ErrorCode.STORAGE_DELETE_FAILED, "文件删除失败");
        assertThatThrownBy(() -> service.uploadResume(12L, file())).isSameAs(persistence.saveError);
        assertThat(persistence.saveError.getSuppressed()).containsExactly(storage.deleteError);
        assertThat(storage.deletedKey).isEqualTo("resumes/new.txt");
    }

    @Test
    void enqueueFailureReturnsRealStatusAndKeepsUploadedFile() {
        producer.accepted = false;
        var result = service.uploadResume(12L, file());
        assertThat(result.get("enqueueAccepted")).isEqualTo(false);
        assertThat(((java.util.Map<?, ?>) result.get("resume")).get("analyzeStatus")).isEqualTo("FAILED");
        assertThat(persistence.failedId).isEqualTo(42L);
        assertThat(storage.deletedKey).isNull();
    }

    @Test
    void failedDuplicateDoesNotPretendQueuedOrEnqueueAgain() {
        ResumeEntity existing = resume(7L, "resume.txt", "key", "url");
        existing.setAnalyzeStatusEnum(AsyncTaskStatus.FAILED);
        persistence.existing = Optional.of(existing);
        var result = service.uploadResume(12L, file());
        assertThat(result.get("enqueueAccepted")).isEqualTo(false);
        assertThat(((java.util.Map<?, ?>) result.get("resume")).get("analyzeStatus")).isEqualTo("FAILED");
        assertThat(producer.sends).isZero();
    }

    @Test
    void reanalyzeEnqueuesAfterResetAndReportsDeliveryFailure() {
        service.reanalyze(12L, 7L);
        assertThat(producer.sends).isEqualTo(1);
        producer.accepted = false;
        assertThatThrownBy(() -> service.reanalyze(12L, 7L)).isInstanceOf(BusinessException.class);
        assertThat(persistence.failedId).isEqualTo(7L);
    }

    private void assertBadRequest(MultipartFile file) {
        assertThatThrownBy(() -> service.uploadResume(12L, file))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
    }

    private MockMultipartFile file() {
        return new MockMultipartFile("file", "简历.txt", "text/plain",
                "Java 简历正文".getBytes(StandardCharsets.UTF_8));
    }

    private static ResumeEntity resume(Long id, String filename, String key, String url) {
        ResumeEntity resume = new ResumeEntity();
        resume.setId(id);
        resume.setOriginalFilename(filename);
        resume.setStorageKey(key);
        resume.setStorageUrl(url);
        return resume;
    }

    private static class StubParser extends ResumeParseService {
        private String contentType = "text/plain";
        private String text = "Java 简历正文";
        private int parses;

        StubParser() {
            super(null, null);
        }

        @Override
        public String detectContentType(MultipartFile file) {
            return contentType;
        }

        @Override
        public String parseResume(MultipartFile file) {
            parses++;
            return text;
        }
    }

    private static class StubStorage extends FileStorageService {
        private int uploads;
        private String deletedKey;
        private RuntimeException uploadError;
        private RuntimeException deleteError;

        StubStorage() {
            super(null, null);
        }

        @Override
        public String uploadResume(MultipartFile file) {
            uploads++;
            if (uploadError != null) throw uploadError;
            return "resumes/new.txt";
        }

        @Override
        public String getFileUrl(String key) {
            return "http://storage/bucket/" + key;
        }

        @Override
        public void deleteResume(String key) {
            deletedKey = key;
            if (deleteError != null) throw deleteError;
        }
    }

    private static class StubPersistence extends ResumePersistenceService {
        private Optional<ResumeEntity> existing = Optional.empty();
        private int lookups;
        private int saves;
        private String savedText;
        private RuntimeException saveError;
        private Long failedId;

        StubPersistence() {
            super(null, null, null, null);
        }

        @Override
        public Optional<ResumeEntity> findExistingResume(Long accountId, MultipartFile file) {
            lookups++;
            return existing;
        }

        @Override
        public ResumeEntity saveResume(Long accountId, MultipartFile file, String text, String key, String url) {
            saves++;
            savedText = text;
            if (saveError != null) throw saveError;
            return resume(42L, file.getOriginalFilename(), key, url);
        }

        @Override
        public void markEnqueueFailed(Long id) {
            failedId = id;
        }

        @Override
        public boolean prepareReanalysis(Long accountId, Long id) {
            return true;
        }
    }

    private static class StubProducer extends AnalyzeStreamProducer {
        private final StubPersistence persistence;
        private boolean accepted = true;
        private int sends;

        StubProducer(StubPersistence persistence) {
            super(null, persistence);
            this.persistence = persistence;
        }

        @Override
        public boolean sendAnalyzeTask(Long id) {
            sends++;
            if (!accepted) persistence.markEnqueueFailed(id);
            return accepted;
        }
    }
}
