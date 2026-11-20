package com.scnu.interview_guide.modules.resume.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.export.PdfExportService;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeRequest;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeView;
import com.scnu.interview_guide.modules.hireuresume.enums.ResumeGender;
import com.scnu.interview_guide.modules.resume.entity.ResumeAnalysisEntity;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** 验证实际 PDF 的中文、分页、历史数据读取和业务错误，不调用模型。 */
class ResumeExportTests {
    private final ResumePersistenceService persistence = mock(ResumePersistenceService.class);
    private final ResumeHistoryService history = new ResumeHistoryService(persistence,
            new ObjectMapper(), new PdfExportService(), null);

    @Test
    void exportsChineseReportWithAllScoresAndSuggestionsAcrossPages() throws Exception {
        ResumeEntity resume = new ResumeEntity();
        resume.setId(7L);
        resume.setOriginalFilename("Java后端简历.pdf");
        resume.setUploadedAt(LocalDateTime.of(2026, 11, 14, 10, 0));
        ResumeAnalysisEntity analysis = new ResumeAnalysisEntity();
        analysis.setOverallScore(83);
        analysis.setContentScore(13);
        analysis.setStructureScore(12);
        analysis.setSkillMatchScore(17);
        analysis.setExpressionScore(8);
        analysis.setProjectScore(33);
        analysis.setSummary("熟悉 Java、Spring Boot 和 PostgreSQL，具备后端开发基础。");
        analysis.setStrengthsJson("[\"有实际项目经验\",\"① 熟悉 Redis 异步任务\"]");
        String recommendation = "补充项目中承担的职责、数据库事务和消息重试的设计依据。".repeat(55);
        analysis.setSuggestionsJson("[{\"category\":\"项目经验\",\"priority\":\"高\",\"issue\":\"缺少量化结果\","
                + "\"recommendation\":\"" + recommendation + "\"}]");
        when(persistence.requireOwned(12L, 7L)).thenReturn(resume);
        when(persistence.getLatestAnalysis(7L)).thenReturn(Optional.of(analysis));

        var result = history.exportAnalysisPdf(12L, 7L);
        assertThat(result.filename()).isEqualTo("简历分析报告_Java后端简历.pdf");
        try (PdfDocument pdf = new PdfDocument(new PdfReader(new ByteArrayInputStream(result.pdfBytes())))) {
            assertThat(pdf.getNumberOfPages()).isGreaterThan(1);
            StringBuilder text = new StringBuilder();
            for (int page = 1; page <= pdf.getNumberOfPages(); page++) {
                text.append(PdfTextExtractor.getTextFromPage(pdf.getPage(page)));
            }
            assertThat(text.toString()).contains("简历分析报告", "83 / 100", "33 / 40", "①",
                    "有实际项目经验", "缺少量化结果");
            assertThat(text.toString().replaceAll("\\s+", "")).contains(recommendation);
        }
        Path output = Path.of("target", "pdf-preview", "resume-analysis-sample.pdf");
        Files.createDirectories(output.getParent());
        Files.write(output, result.pdfBytes());
        verify(persistence).getLatestAnalysis(7L);
    }

    @Test
    void missingResumeOrReportReturnsSpecificBusinessError() {
        when(persistence.requireOwned(12L, 7L)).thenThrow(new BusinessException(ErrorCode.RESUME_NOT_FOUND));
        assertThatThrownBy(() -> history.exportAnalysisPdf(12L, 7L))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.RESUME_NOT_FOUND));
        doReturn(new ResumeEntity()).when(persistence).requireOwned(12L, 7L);
        when(persistence.getLatestAnalysis(7L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> history.exportAnalysisPdf(12L, 7L))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.RESUME_ANALYSIS_NOT_FOUND));
    }

    @Test
    void corruptStoredReportReturnsSanitizedExportError() {
        when(persistence.requireOwned(12L, 7L)).thenReturn(new ResumeEntity());
        ResumeAnalysisEntity analysis = new ResumeAnalysisEntity();
        analysis.setStrengthsJson("invalid private data");
        when(persistence.getLatestAnalysis(7L)).thenReturn(Optional.of(analysis));
        assertThatThrownBy(() -> history.exportAnalysisPdf(12L, 7L))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getErrorCode()).isEqualTo(ErrorCode.EXPORT_PDF_FAILED);
                    assertThat(error.getMessage()).doesNotContain("private data");
                });
    }

    @Test
    void exportsChineseHireUOnlineResumeWithoutContactDetails() throws Exception {
        OnlineResumeView resume = new OnlineResumeView(15L, 12L, "用户faj", null, "小帆",
                ResumeGender.UNDISCLOSED, 26, List.of("Java 后端开发"), List.of("Java", "Spring Boot"),
                List.of(new OnlineResumeRequest.WorkExperience("甲公司", "后端工程师", LocalDate.of(2023, 7, 1),
                        null, true, "负责服务开发和维护。")),
                List.of(new OnlineResumeRequest.ProjectExperience("招聘平台", "后端开发", LocalDate.of(2024, 1, 1),
                        null, List.of("Java", "PostgreSQL"), "实现岗位和消息服务。")),
                List.of(new OnlineResumeRequest.EducationExperience("华南师范大学", "计算机", "本科",
                        LocalDate.of(2019, 9, 1), LocalDate.of(2023, 6, 30))), true, LocalDateTime.now());

        byte[] bytes = new PdfExportService().exportOnlineResume(resume);

        try (PdfDocument pdf = new PdfDocument(new PdfReader(new ByteArrayInputStream(bytes)))) {
            StringBuilder text = new StringBuilder();
            for (int page = 1; page <= pdf.getNumberOfPages(); page++) {
                text.append(PdfTextExtractor.getTextFromPage(pdf.getPage(page)));
            }
            assertThat(text.toString()).contains("小帆", "Java 后端开发", "工作经历", "甲公司",
                    "招聘平台", "华南师范大学", "26岁");
            assertThat(text.toString()).doesNotContain("手机", "微信");
        }
    }
}
