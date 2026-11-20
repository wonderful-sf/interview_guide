package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.common.annotation.RateLimit;
import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.infrastructure.file.FileStorageService;
import com.scnu.interview_guide.modules.knowledgebase.dto.*;
import com.scnu.interview_guide.modules.knowledgebase.service.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;

/** 文档管理、后台向量化与同步 RAG 问答接口。 */
@RestController
@RequestMapping("/api/knowledgebase")
@RequiredArgsConstructor
public class KnowledgeBaseController {
    private final KnowledgeBaseUploadService uploadService;
    private final KnowledgeBaseListService listService;
    private final KnowledgeBaseDeleteService deleteService;
    private final FileStorageService storage;
    private final KnowledgeBaseVectorEnqueueService enqueue;
    private final KnowledgeBaseQueryService queryService;

    @PostMapping("/query")
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 10)
    @RateLimit(dimension = RateLimit.Dimension.IP, count = 10)
    public Result<QueryResponse> query(@Valid @RequestBody QueryRequest request) {
        return Result.success(queryService.queryKnowledgeBase(request));
    }

    @PostMapping(value = "/query/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 5)
    @RateLimit(dimension = RateLimit.Dimension.IP, count = 5)
    public Flux<ServerSentEvent<String>> queryStream(@Valid @RequestBody QueryRequest request) {
        return queryService.answerQuestionStream(request, List.of()).map(RagStreamEvents::data)
                .onErrorResume(error -> Flux.just(RagStreamEvents.error(error)));
    }

    @PostMapping("/{id}/revectorize")
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 2)
    @RateLimit(dimension = RateLimit.Dimension.IP, count = 2)
    public Result<Void> revectorize(@PathVariable Long id) {
        enqueue.revectorize(id);
        return Result.success(null);
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 3)
    @RateLimit(dimension = RateLimit.Dimension.IP, count = 3)
    public Result<Map<String, Object>> upload(@RequestParam("file") MultipartFile file,
            @RequestParam(required = false) String name, @RequestParam(required = false) String category) {
        return Result.success(uploadService.uploadKnowledgeBase(file, name, category));
    }

    @GetMapping("/list")
    public Result<List<KnowledgeBaseListItemDTO>> list(@RequestParam(required = false) String sortBy,
            @RequestParam(required = false) String vectorStatus) {
        return Result.success(listService.listKnowledgeBases(vectorStatus, sortBy));
    }

    @GetMapping("/{id}")
    public Result<KnowledgeBaseListItemDTO> detail(@PathVariable Long id) {
        return Result.success(listService.getKnowledgeBase(id));
    }

    @GetMapping("/{id}/text")
    public Result<String> text(@PathVariable Long id) {
        return Result.success(listService.getDocumentText(id));
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<byte[]> download(@PathVariable Long id) {
        var entity = listService.getEntityForDownload(id);
        byte[] content = storage.downloadFile(entity.getStorageKey());
        String filename = URLEncoder.encode(entity.getOriginalFilename(), StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + filename + "\"; filename*=UTF-8''" + filename)
                .contentType(MediaType.parseMediaType(entity.getContentType())).body(content);
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        deleteService.deleteKnowledgeBase(id);
        return Result.success(null);
    }

    @GetMapping("/categories")
    public Result<List<String>> categories() { return Result.success(listService.getAllCategories()); }

    @GetMapping("/category/{category}")
    public Result<List<KnowledgeBaseListItemDTO>> byCategory(@PathVariable String category) {
        return Result.success(listService.listByCategory(category));
    }

    @GetMapping("/uncategorized")
    public Result<List<KnowledgeBaseListItemDTO>> uncategorized() {
        return Result.success(listService.listByCategory(null));
    }

    @PutMapping("/{id}/category")
    public Result<Void> updateCategory(@PathVariable Long id, @Valid @RequestBody UpdateCategoryRequest request) {
        listService.updateCategory(id, request.category());
        return Result.success(null);
    }

    @GetMapping("/search")
    public Result<List<KnowledgeBaseListItemDTO>> search(@RequestParam String keyword) {
        return Result.success(listService.search(keyword));
    }

    @GetMapping("/stats")
    public Result<KnowledgeBaseStatsDTO> stats() { return Result.success(listService.getStatistics()); }
}
