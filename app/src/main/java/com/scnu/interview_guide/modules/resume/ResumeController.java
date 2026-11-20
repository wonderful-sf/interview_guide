package com.scnu.interview_guide.modules.resume;

import com.scnu.interview_guide.common.annotation.RateLimit;
import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.resume.dto.ResumeDetailDTO;
import com.scnu.interview_guide.modules.resume.dto.ResumeFileDTO;
import com.scnu.interview_guide.modules.resume.dto.ResumeListItemDTO;
import com.scnu.interview_guide.modules.resume.service.ResumeDeleteService;
import com.scnu.interview_guide.modules.resume.service.ResumeHistoryService;
import com.scnu.interview_guide.modules.resume.service.ResumeUploadService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;

/**
 * 简历控制器
 */
@Slf4j
@RestController
@RequestMapping("/api/resumes")
@RequiredArgsConstructor
@Tag(name = "简历管理", description = "简历上传、分析与管理")
public class ResumeController {

    private final ResumeUploadService uploadService;
    private final ResumeDeleteService deleteService;
    private final ResumeHistoryService historyService;

    /**
     * 上传简历
     *
     * @param file 简历文件（支持 PDF、DOCX、DOC、TXT）
     * @return 上传结果，包含简历信息和存储信息
     */
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "上传简历", description = "上传简历文件并提取文本内容，支持 PDF、Word、TXT 格式")
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 5)
    @RateLimit(dimension = RateLimit.Dimension.IP, count = 5)
    public Result<Map<String, Object>> upload(@AuthenticationPrincipal AccountPrincipal account,
                                               @RequestParam("file") MultipartFile file) {
        log.info("收到简历上传请求: filename={}, size={}", file.getOriginalFilename(), file.getSize());

        Map<String, Object> result = uploadService.uploadResume(account.id(), file);

        // 检查是否为重复文件
        boolean isDuplicate = (Boolean) result.get("duplicate");
        if (isDuplicate) {
            log.info("检测到重复简历: filename={}", file.getOriginalFilename());
            return Result.success("检测到相同简历，已返回历史记录", result);
        }

        log.info("简历上传成功: filename={}, resumeId={}",
                file.getOriginalFilename(),
                ((Map<?, ?>) result.get("resume")).get("id"));
        return Result.success(result);
    }

    /**
     * 获取所有简历列表
     */
    @GetMapping
    @Operation(summary = "获取当前账号的简历列表")
    public Result<List<ResumeListItemDTO>> getAllResumes(@AuthenticationPrincipal AccountPrincipal account) {
        List<ResumeListItemDTO> resumes = historyService.getAllResumes(account.id());
        return Result.success(resumes);
    }

    /** 返回供聊天发送时选择的本人文件。 */
    @GetMapping("/files")
    @Operation(summary = "获取当前账号上传的简历文件")
    public Result<List<ResumeFileDTO>> listFiles(@AuthenticationPrincipal AccountPrincipal account) {
        return Result.success(historyService.listFiles(account.id()));
    }

    /**
     * 获取简历详情
     */
    @GetMapping("/{id}/detail")
    @Operation(summary = "获取简历详情", description = "获取指定简历的详细信息")
    public Result<ResumeDetailDTO> getResumeDetail(@AuthenticationPrincipal AccountPrincipal account,
                                                    @PathVariable Long id) {
        ResumeDetailDTO detail = historyService.getResumeDetail(account.id(), id);
        return Result.success(detail);
    }

    /** 导出数据库中最新的简历分析报告，不重新调用模型。 */
    @GetMapping("/{id}/export")
    @Operation(summary = "导出简历分析报告 PDF")
    public ResponseEntity<byte[]> exportAnalysisPdf(@AuthenticationPrincipal AccountPrincipal account,
                                                     @PathVariable Long id) {
        var result = historyService.exportAnalysisPdf(account.id(), id);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(result.filename(), StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.APPLICATION_PDF)
                .body(result.pdfBytes());
    }

    /**
     * 健康检查接口
     */
    @GetMapping("/health")
    @Operation(summary = "健康检查", description = "检查简历服务是否正常运行")
    public Result<Map<String, String>> health() {
        return Result.success(Map.of(
            "status", "UP",
            "service", "AI Interview Platform - Resume Service"
        ));
    }

    /** 重新分析简历，供失败后的手动重试使用。 */
    @PostMapping("/{id}/reanalyze")
    @Operation(summary = "重新分析简历")
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 2)
    @RateLimit(dimension = RateLimit.Dimension.IP, count = 2)
    public Result<Void> reanalyze(@AuthenticationPrincipal AccountPrincipal account, @PathVariable Long id) {
        uploadService.reanalyze(account.id(), id);
        return Result.success();
    }

    /**
     * 删除简历
     *
     * @param id 简历ID
     * @return 删除结果
     */
    @DeleteMapping("/{id}")
    @Operation(summary = "删除简历", description = "删除指定ID的简历及其存储文件")
    public Result<Void> deleteResume(@AuthenticationPrincipal AccountPrincipal account, @PathVariable Long id) {
        log.info("收到删除简历请求: id={}", id);
        deleteService.deleteResume(account.id(), id);
        return Result.success();
    }
}
