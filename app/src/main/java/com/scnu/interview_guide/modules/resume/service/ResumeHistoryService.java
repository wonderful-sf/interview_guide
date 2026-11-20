package com.scnu.interview_guide.modules.resume.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.model.AsyncTaskStatus;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.infrastructure.export.PdfExportService;
import com.scnu.interview_guide.modules.resume.dto.ResumeAnalysisResponse;
import com.scnu.interview_guide.modules.resume.entity.ResumeAnalysisEntity;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import com.scnu.interview_guide.modules.resume.dto.ResumeDetailDTO;
import com.scnu.interview_guide.modules.resume.dto.ResumeFileDTO;
import com.scnu.interview_guide.modules.resume.dto.ResumeListItemDTO;
import com.scnu.interview_guide.modules.interview.service.InterviewPersistenceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 简历历史服务
 * 简历历史查询和导出
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResumeHistoryService {

    private final ResumePersistenceService persistenceService;
    private final ObjectMapper objectMapper;
    private final PdfExportService pdfExportService;
    private final InterviewPersistenceService interviews;

    /** 查询最新报告并生成 PDF；没有分析结果时返回明确的业务错误。 */
    public ExportResult exportAnalysisPdf(Long accountId, Long id) {
        ResumeEntity resume = persistenceService.requireOwned(accountId, id);
        ResumeAnalysisEntity entity = persistenceService.getLatestAnalysis(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESUME_ANALYSIS_NOT_FOUND, "简历分析结果不存在"));
        try {
            List<String> strengths = entity.getStrengthsJson() == null ? List.of()
                    : objectMapper.readValue(entity.getStrengthsJson(), new TypeReference<List<String>>() {});
            List<ResumeAnalysisResponse.Suggestion> suggestions = entity.getSuggestionsJson() == null ? List.of()
                    : objectMapper.readValue(entity.getSuggestionsJson(),
                            new TypeReference<List<ResumeAnalysisResponse.Suggestion>>() {});
            ResumeAnalysisResponse analysis = new ResumeAnalysisResponse(entity.getOverallScore(),
                    new ResumeAnalysisResponse.ScoreDetail(entity.getContentScore(), entity.getStructureScore(),
                            entity.getSkillMatchScore(), entity.getExpressionScore(), entity.getProjectScore()),
                    entity.getSummary(), strengths, suggestions, resume.getResumeText());
            byte[] bytes = pdfExportService.exportResumeAnalysis(resume, analysis);
            String name = resume.getOriginalFilename() == null ? "简历" : resume.getOriginalFilename();
            // 文件名只用于下载，不把路径或控制字符带入响应头。
            name = name.replaceAll("[\\p{Cntrl}\\\\/]", "_");
            int extension = name.lastIndexOf('.');
            if (extension > 0) name = name.substring(0, extension);
            return new ExportResult(bytes, "简历分析报告_" + name + ".pdf");
        } catch (Exception error) {
            log.error("导出简历报告失败: resumeId={}", id, ErrorLogSanitizer.forLogging(error));
            throw new BusinessException(ErrorCode.EXPORT_PDF_FAILED, "PDF 导出失败，请稍后重试");
        }
    }

    public record ExportResult(byte[] pdfBytes, String filename) {
    }

    /** 只列出本账号可发送的已上传文件。 */
    public List<ResumeFileDTO> listFiles(Long accountId) {
        return persistenceService.findFiles(accountId).stream()
                .map(resume -> new ResumeFileDTO(resume.getId(), resume.getOriginalFilename()))
                .toList();
    }

    /**
     * 获取所有简历列表
     */
    public List<ResumeListItemDTO> getAllResumes(Long accountId) {
        List<ResumeEntity> resumes = persistenceService.findAllResumes(accountId);

        return resumes.stream().map(resume -> {
            // 获取最新分析结果的分数
            Integer latestScore = null;
            LocalDateTime lastAnalyzedAt = null;
            Optional<ResumeAnalysisEntity> analysisOpt = persistenceService.getLatestAnalysis(resume.getId());
            if (analysisOpt.isPresent()) {
                ResumeAnalysisEntity analysis = analysisOpt.get();
                latestScore = analysis.getOverallScore();
                lastAnalyzedAt = analysis.getAnalyzedAt();
            }

            // 转换分析状态
            AsyncTaskStatus analyzeStatus = resume.getAnalyzeStatusEnum();

            return new ResumeListItemDTO(
                resume.getId(),
                resume.getOriginalFilename(),
                resume.getFileSize(),
                resume.getUploadedAt(),
                resume.getAccessCount(),
                latestScore,
                lastAnalyzedAt,
                interviews.list(resume.getId()).size(),
                analyzeStatus,          // 分析状态（枚举）
                resume.getAnalyzeError()    // 分析错误信息
            );
        }).toList();
    }

    /**
     * 获取简历详情
     */
    public ResumeDetailDTO getResumeDetail(Long accountId, Long id) {
        ResumeEntity resume = persistenceService.requireOwned(accountId, id);

        // 获取所有分析记录
        List<ResumeAnalysisEntity> analyses = persistenceService.findAnalysesByResumeId(id);
        List<ResumeDetailDTO.AnalysisHistoryDTO> analysisHistory = analyses.stream()
            .map(this::convertToAnalysisHistoryDTO)
            .toList();

        return new ResumeDetailDTO(
            resume.getId(),
            resume.getOriginalFilename(),
            resume.getFileSize(),
            resume.getContentType(),
            resume.getStorageUrl(),
            resume.getUploadedAt(),
            resume.getAccessCount(),
            resume.getResumeText(),
            resume.getAnalyzeStatusEnum(),
            resume.getAnalyzeError(),
            analysisHistory,
            interviews.list(id).stream().map(e -> new ResumeDetailDTO.InterviewHistoryItemDTO(
                    e.getId(), e.getSessionId(), e.getTotalQuestions(), e.getStatus(), e.getEvaluateStatus(),
                    e.getEvaluateError(), e.getOverallScore(), e.getCreatedAt(), e.getCompletedAt())).toList()
        );
    }

    /**
     * 转换分析实体为 DTO
     */
    private ResumeDetailDTO.AnalysisHistoryDTO convertToAnalysisHistoryDTO(ResumeAnalysisEntity entity) {
        List<String> strengths = extractStrengths(entity);
        List<Object> suggestions = extractSuggestions(entity);

        return new ResumeDetailDTO.AnalysisHistoryDTO(
            entity.getId(),
            entity.getOverallScore(),
            entity.getContentScore(),
            entity.getStructureScore(),
            entity.getSkillMatchScore(),
            entity.getExpressionScore(),
            entity.getProjectScore(),
            entity.getSummary(),
            entity.getAnalyzedAt(),
            strengths,
            suggestions
        );
    }

    /**
     * 从 JSON 提取 strengths
     */
    private List<String> extractStrengths(ResumeAnalysisEntity entity) {
        try {
            if (entity.getStrengthsJson() != null) {
                return objectMapper.readValue(
                    entity.getStrengthsJson(),
                    new TypeReference<List<String>>() {}
                );
            }
        } catch (Exception e) {
            log.error("解析 strengths JSON 失败", e);
        }
        return List.of();
    }

    /**
     * 从 JSON 提取 suggestions
     */
    private List<Object> extractSuggestions(ResumeAnalysisEntity entity) {
        try {
            if (entity.getSuggestionsJson() != null) {
                return objectMapper.readValue(
                    entity.getSuggestionsJson(),
                    new TypeReference<List<Object>>() {}
                );
            }
        } catch (Exception e) {
            log.error("解析 suggestions JSON 失败", e);
        }
        return List.of();
    }
}
