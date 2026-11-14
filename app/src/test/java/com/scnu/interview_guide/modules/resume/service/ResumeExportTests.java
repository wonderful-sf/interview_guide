package com.scnu.interview_guide.modules.resume.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.export.PdfExportService;
import com.scnu.interview_guide.modules.resume.entity.ResumeAnalysisEntity;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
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
        when(persistence.findById(7L)).thenReturn(Optional.of(resume));
        when(persistence.getLatestAnalysis(7L)).thenReturn(Optional.of(analysis));

        var result = history.exportAnalysisPdf(7L);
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
        when(persistence.findById(7L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> history.exportAnalysisPdf(7L))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.RESUME_NOT_FOUND));
        when(persistence.findById(7L)).thenReturn(Optional.of(new ResumeEntity()));
        when(persistence.getLatestAnalysis(7L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> history.exportAnalysisPdf(7L))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.RESUME_ANALYSIS_NOT_FOUND));
    }

    @Test
    void corruptStoredReportReturnsSanitizedExportError() {
        when(persistence.findById(7L)).thenReturn(Optional.of(new ResumeEntity()));
        ResumeAnalysisEntity analysis = new ResumeAnalysisEntity();
        analysis.setStrengthsJson("invalid private data");
        when(persistence.getLatestAnalysis(7L)).thenReturn(Optional.of(analysis));
        assertThatThrownBy(() -> history.exportAnalysisPdf(7L))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getErrorCode()).isEqualTo(ErrorCode.EXPORT_PDF_FAILED);
                    assertThat(error.getMessage()).doesNotContain("private data");
                });
    }
}
