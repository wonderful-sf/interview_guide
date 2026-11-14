package com.scnu.interview_guide.modules.resume.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.file.FileHashService;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import com.scnu.interview_guide.common.model.AsyncTaskStatus;
import com.scnu.interview_guide.modules.resume.dto.ResumeAnalysisResponse;
import com.scnu.interview_guide.modules.resume.mapper.ResumeMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = ResumePersistenceServiceTests.TestConfig.class)
@Transactional
class ResumePersistenceServiceTests {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ResumeMapper mapper;

    @Autowired
    private FileHashService fileHashService;

    @Autowired
    private ResumePersistenceService persistenceService;

    @Autowired
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    @BeforeEach
    void createTemporaryTable() {
        // 事务连接的临时表遮蔽业务表，测试结束自动回滚。
        jdbcTemplate.execute("""
                CREATE TEMP TABLE resumes
                (LIKE public.resumes INCLUDING ALL) ON COMMIT DROP
                """);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT pg_my_temp_schema() = (
                    SELECT relnamespace FROM pg_class WHERE oid = 'resumes'::regclass
                )
                """, Boolean.class)).isTrue();
        jdbcTemplate.execute("CREATE TEMP TABLE resume_analyses (LIKE public.resume_analyses INCLUDING ALL) ON COMMIT DROP");
    }

    @Test
    @DisplayName("首次保存写入元数据和正文，初始化上传与访问记录，并可按哈希再次找到")
    void saveResumeInitializesMetadataAndAccess() {
        MockMultipartFile uploaded = file("简历.txt", "Java 简历正文");
        LocalDateTime before = LocalDateTime.now().minusSeconds(1);

        ResumeEntity saved = persistenceService.saveResume(uploaded, "Java 简历正文",
                "resumes/test.txt", "https://example.com/resumes/test.txt");

        assertThat(saved.getId()).isPositive();
        assertThat(saved.getFileHash()).isEqualTo(fileHashService.calculateHash(uploaded));
        assertThat(saved.getOriginalFilename()).isEqualTo("简历.txt");
        assertThat(saved.getFileSize()).isEqualTo(uploaded.getSize());
        assertThat(saved.getContentType()).isEqualTo("text/plain");
        assertThat(saved.getStorageKey()).isEqualTo("resumes/test.txt");
        assertThat(saved.getStorageUrl()).isEqualTo("https://example.com/resumes/test.txt");
        assertThat(saved.getResumeText()).isEqualTo("Java 简历正文");
        assertThat(saved.getAccessCount()).isEqualTo(1);
        assertThat(saved.getUploadedAt()).isBetween(before, LocalDateTime.now());
        assertThat(saved.getLastAccessedAt()).isEqualTo(saved.getUploadedAt());

        ResumeEntity stored = mapper.selectById(saved.getId());
        // PostgreSQL TIMESTAMP(6) 保存微秒，Java LocalDateTime 可携带纳秒。
        assertThat(stored).usingRecursiveComparison()
                .ignoringFields("uploadedAt", "lastAccessedAt", "analyzeUpdatedAt").isEqualTo(saved);
        assertThat(stored.getUploadedAt()).isBetween(before, LocalDateTime.now());
        assertThat(stored.getLastAccessedAt()).isEqualTo(stored.getUploadedAt());

        ResumeEntity duplicate = persistenceService.findExistingResume(file("改名.txt", "Java 简历正文"))
                .orElseThrow();
        assertThat(duplicate.getId()).isEqualTo(saved.getId());
        assertThat(duplicate.getAccessCount()).isEqualTo(2);
        assertThat(duplicate.getUploadedAt()).isEqualTo(stored.getUploadedAt());
        assertThat(mapper.selectCount(null)).isEqualTo(1);
    }

    @Test
    @DisplayName("数据库拒绝重复哈希时返回原项目的简历上传失败错误码")
    void duplicateSaveReturnsUploadFailure() {
        MockMultipartFile uploaded = file("resume.txt", "相同内容");
        persistenceService.saveResume(uploaded, "相同内容", "test/first", "test/first");

        assertThatThrownBy(() -> persistenceService.saveResume(uploaded, "相同内容", "test/second", "test/second"))
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.RESUME_UPLOAD_FAILED);
                    assertThat(exception.getErrorCode().getCode()).isEqualTo(2003);
                    assertThat(exception.getMessage()).isEqualTo("保存简历失败");
                });
    }

    @Test
    @DisplayName("相同内容改名仍命中简历，每次命中累计访问记录，不同内容不修改已有记录")
    void findExistingResumeUpdatesAccessOnlyOnMatch() {
        MockMultipartFile original = file("original.txt", "简历正文");
        MockMultipartFile renamed = file("renamed.txt", "简历正文");
        LocalDateTime previous = LocalDateTime.now().minusDays(1).withNano(0);
        ResumeEntity entity = new ResumeEntity();
        entity.setFileHash(fileHashService.calculateHash(original));
        entity.setOriginalFilename(original.getOriginalFilename());
        entity.setFileSize(original.getSize());
        entity.setContentType("text/plain");
        entity.setResumeText("简历正文");
        entity.setUploadedAt(previous);
        entity.setLastAccessedAt(previous);
        entity.setAccessCount(1);
        entity.setAnalyzeStatusEnum(AsyncTaskStatus.PENDING);
        mapper.insert(entity);

        assertThat(persistenceService.findExistingResume(file("original.txt", "不同内容"))).isEmpty();
        assertThat(mapper.selectById(entity.getId())).usingRecursiveComparison().isEqualTo(entity);

        ResumeEntity found = persistenceService.findExistingResume(renamed).orElseThrow();
        assertThat(found.getId()).isEqualTo(entity.getId());
        assertThat(found.getAccessCount()).isEqualTo(2);
        assertThat(found.getLastAccessedAt()).isAfter(previous);
        assertThat(found).usingRecursiveComparison()
                .ignoringFields("accessCount", "lastAccessedAt").isEqualTo(entity);
        assertThat(mapper.selectById(entity.getId())).usingRecursiveComparison().isEqualTo(found);

        ResumeEntity repeated = persistenceService.findExistingResume(original).orElseThrow();
        assertThat(repeated.getAccessCount()).isEqualTo(3);
        assertThat(repeated.getLastAccessedAt()).isAfterOrEqualTo(found.getLastAccessedAt());
        assertThat(mapper.selectCount(null)).isEqualTo(1);
    }

    @Test
    @DisplayName("文件读取失败向调用方抛出业务异常，不作为未重复处理")
    void fileReadFailureIsNotReportedAsMissing() {
        MockMultipartFile unreadable = new MockMultipartFile("file", new byte[]{1}) {
            @Override
            public byte[] getBytes() throws IOException {
                throw new IOException("测试文件读取失败");
            }
        };

        assertThatThrownBy(() -> persistenceService.findExistingResume(unreadable))
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
                    assertThat(exception.getMessage()).isEqualTo("计算文件哈希失败");
                });
    }

    @Test
    void onlyCurrentAttemptCanCompleteAndZeroScoreIsAValidResult() {
        ResumeEntity resume = saveForAnalysis();
        assertThat(persistenceService.claimAnalysis(resume.getId(), "attempt-a")).isTrue();
        assertThat(persistenceService.claimAnalysis(resume.getId(), "duplicate")).isFalse();
        assertThat(persistenceService.completeAnalysis(resume.getId(), "old-attempt", analysis())).isFalse();
        assertThat(persistenceService.completeAnalysis(resume.getId(), "attempt-a", analysis())).isTrue();
        assertThat(persistenceService.completeAnalysis(resume.getId(), "attempt-a", analysis())).isFalse();
        assertThat(mapper.selectById(resume.getId()).getAnalyzeStatusEnum()).isEqualTo(AsyncTaskStatus.COMPLETED);
        assertThat(persistenceService.findAnalysesByResumeId(resume.getId())).hasSize(1);
        assertThat(persistenceService.failAnalysis(resume.getId(), "attempt-a", false)).isFalse();
    }

    @Test
    void activeAttemptCanRenewButStaleAndCompletedAttemptsCannot() {
        ResumeEntity resume = saveForAnalysis();
        persistenceService.claimAnalysis(resume.getId(), "active");
        LocalDateTime oldTime = LocalDateTime.now().minusSeconds(200).withNano(0);
        jdbcTemplate.update("UPDATE resumes SET analyze_updated_at = ? WHERE id = ?", oldTime, resume.getId());

        assertThat(persistenceService.renewAnalysis(resume.getId(), "old")).isFalse();
        assertThat(mapper.selectById(resume.getId()).getAnalyzeUpdatedAt()).isEqualTo(oldTime);
        assertThat(persistenceService.renewAnalysis(resume.getId(), "active")).isTrue();
        assertThat(persistenceService.recoverStaleAnalyses(LocalDateTime.now().minusSeconds(180),
                LocalDateTime.now().minusSeconds(180), 3)).isEmpty();
        assertThat(persistenceService.completeAnalysis(resume.getId(), "active", analysis())).isTrue();
        assertThat(persistenceService.renewAnalysis(resume.getId(), "active")).isFalse();
    }

    @Test
    void timedOutAttemptCannotOverwriteRecoveredTask() {
        ResumeEntity resume = saveForAnalysis();
        persistenceService.claimAnalysis(resume.getId(), "old");
        jdbcTemplate.update("UPDATE resumes SET analyze_updated_at = ? WHERE id = ?",
                LocalDateTime.now().minusHours(1), resume.getId());
        assertThat(persistenceService.recoverStaleAnalyses(LocalDateTime.now().minusMinutes(5),
                LocalDateTime.now().minusMinutes(5), 3)).containsExactly(resume.getId());
        assertThat(persistenceService.claimAnalysis(resume.getId(), "new")).isTrue();
        assertThat(persistenceService.completeAnalysis(resume.getId(), "old", analysis())).isFalse();
        assertThat(persistenceService.failAnalysis(resume.getId(), "old", false)).isFalse();
        assertThat(persistenceService.completeAnalysis(resume.getId(), "new", analysis())).isTrue();
    }

    @Test
    void recoveryIsBoundedAndManualRetryResetsCounter() {
        ResumeEntity resume = saveForAnalysis();
        jdbcTemplate.update("UPDATE resumes SET analyze_updated_at = ?, analyze_recovery_count = 3 WHERE id = ?",
                LocalDateTime.now().minusHours(1), resume.getId());
        assertThat(persistenceService.recoverStaleAnalyses(LocalDateTime.now().minusMinutes(5),
                LocalDateTime.now().minusMinutes(5), 3)).isEmpty();
        assertThat(mapper.selectById(resume.getId()).getAnalyzeStatusEnum()).isEqualTo(AsyncTaskStatus.FAILED);
        assertThat(persistenceService.prepareReanalysis(resume.getId())).isTrue();
        ResumeEntity reset = mapper.selectById(resume.getId());
        assertThat(reset.getAnalyzeRecoveryCount()).isZero();
        assertThat(reset.getAnalyzeError()).isNull();
        assertThat(reset.getAnalyzeStatusEnum()).isEqualTo(AsyncTaskStatus.PENDING);
        assertThat(persistenceService.prepareReanalysis(resume.getId())).isFalse();
    }

    @Test
    void analysisHistoryAndDetailExposeCurrentStatusAndError() {
        ResumeEntity resume = saveForAnalysis();
        persistenceService.claimAnalysis(resume.getId(), "attempt");
        persistenceService.failAnalysis(resume.getId(), "attempt", false);
        ResumeHistoryService history = new ResumeHistoryService(persistenceService,
                new com.fasterxml.jackson.databind.ObjectMapper(), null,
                org.mockito.Mockito.mock(com.scnu.interview_guide.modules.interview.service.InterviewPersistenceService.class));
        var detail = history.getResumeDetail(resume.getId());
        assertThat(detail.analyzeStatus()).isEqualTo(AsyncTaskStatus.FAILED);
        assertThat(detail.analyzeError()).isEqualTo("简历分析失败，请稍后重新分析");
        assertThat(history.getAllResumes().getFirst().analyzeStatus()).isEqualTo(AsyncTaskStatus.FAILED);
    }

    @Test
    void failedResultInsertRollsBackCompletedStatus() {
        ResumeEntity resume = saveForAnalysis();
        persistenceService.claimAnalysis(resume.getId(), "attempt");
        jdbcTemplate.execute("ALTER TABLE resume_analyses ADD CONSTRAINT test_score CHECK (overall_score > 0)");
        var nested = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        nested.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_NESTED);
        assertThatThrownBy(() -> nested.executeWithoutResult(status ->
                persistenceService.completeAnalysis(resume.getId(), "attempt", analysis())))
                .isInstanceOf(BusinessException.class);
        assertThat(mapper.selectById(resume.getId()).getAnalyzeStatusEnum()).isEqualTo(AsyncTaskStatus.PROCESSING);
        assertThat(persistenceService.findAnalysesByResumeId(resume.getId())).isEmpty();
    }

    private ResumeEntity saveForAnalysis() {
        return persistenceService.saveResume(file("analysis.txt", "test analysis"), "正文", "test/key", "test/url");
    }

    private ResumeAnalysisResponse analysis() {
        return new ResumeAnalysisResponse(0, new ResumeAnalysisResponse.ScoreDetail(0, 0, 0, 0, 0),
                "待完善", List.of(), List.of(), "正文");
    }

    private MockMultipartFile file(String name, String content) {
        return new MockMultipartFile("file", name, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @MapperScan(basePackageClasses = ResumeMapper.class)
    @Import({FileHashService.class, ResumePersistenceService.class, com.scnu.interview_guide.common.config.JacksonConfig.class})
    static class TestConfig {
    }
}
