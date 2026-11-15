package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.common.annotation.RateLimit;
import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.knowledgebase.dto.QuestionBankDTO.*;
import com.scnu.interview_guide.modules.knowledgebase.service.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.List;

/** 题库接口放模块根包，知识库面试创建由后续面试入口复用。 */
@RestController
@RequestMapping("/api/knowledgebase")
@RequiredArgsConstructor
public class KnowledgeBaseQuestionController {
    private final KnowledgeBaseQuestionService service;
    private final QuestionGenerationService generation;
    @GetMapping("/{id}/questions")
    public Result<List<QuestionDTO>> list(@PathVariable Long id,@RequestParam(required=false) QuestionStatus status,
            @RequestParam(required=false) String category,@RequestParam(required=false) String difficulty,@RequestParam(required=false) String keyword) {
        return Result.success(service.listQuestions(id,status,category,difficulty,keyword));
    }
    @GetMapping("/{id}/questions/categories")
    public Result<List<CategoryCount>> categories(@PathVariable Long id) { return Result.success(service.listCategories(id)); }
    @PostMapping("/{id}/questions")
    public Result<QuestionDTO> create(@PathVariable Long id,@Valid @RequestBody SaveQuestionRequest request) { return Result.success(service.createQuestion(id,request)); }
    @PutMapping("/questions/{questionId}")
    public Result<QuestionDTO> update(@PathVariable Long questionId,@Valid @RequestBody SaveQuestionRequest request) { return Result.success(service.updateQuestion(questionId,request)); }
    @PutMapping("/questions/{questionId}/status")
    public Result<QuestionDTO> status(@PathVariable Long questionId,@Valid @RequestBody UpdateStatusRequest request) { return Result.success(service.updateStatus(questionId,request.status())); }
    @DeleteMapping("/questions/{questionId}")
    public Result<Void> delete(@PathVariable Long questionId) { service.deleteQuestion(questionId); return Result.success(null); }
    @PostMapping("/{id}/questions/generate")
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 2)
    @RateLimit(dimension = RateLimit.Dimension.IP, count = 2)
    public Result<GenerationStatus> generate(@PathVariable Long id,@Valid @RequestBody GenerateRequest request) { return Result.success(generation.submit(id,request)); }
    @GetMapping("/{id}/questions/generation-status")
    public Result<GenerationStatus> generationStatus(@PathVariable Long id) { return Result.success(generation.getStatus(id)); }
}
