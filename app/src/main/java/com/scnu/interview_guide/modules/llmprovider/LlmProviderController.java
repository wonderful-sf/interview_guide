package com.scnu.interview_guide.modules.llmprovider;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.llmprovider.dto.ProviderDTO;
import com.scnu.interview_guide.modules.llmprovider.dto.ProviderDTO.*;
import com.scnu.interview_guide.modules.llmprovider.service.LlmProviderConfigService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/llm-provider")
@RequiredArgsConstructor
public class LlmProviderController {
    private final LlmProviderConfigService service;
    @GetMapping("/list") public Result<List<ProviderDTO>> list() {return Result.success(service.listProviders());}
    @GetMapping("/{id}") public Result<ProviderDTO> get(@PathVariable String id) {return Result.success(service.getProvider(id));}
    @PostMapping public Result<Void> create(@Valid @RequestBody CreateRequest r) {service.createProvider(r);return Result.success(null);}
    @PutMapping("/{id}") public Result<Void> update(@PathVariable String id,@Valid @RequestBody UpdateRequest r) {service.updateProvider(id,r);return Result.success(null);}
    @DeleteMapping("/{id}") public Result<Void> delete(@PathVariable String id) {service.deleteProvider(id);return Result.success(null);}
    @PostMapping("/{id}/test") public Result<TestResult> test(@PathVariable String id) {return Result.success(service.testProvider(id));}
    @PostMapping("/reload") public Result<Void> reload() {service.reloadProviders();return Result.success(null);}
    @GetMapping("/default-provider") public Result<DefaultProvider> defaults() {return Result.success(service.getDefaultProvider());}
    @PutMapping("/default-provider") public Result<Void> defaultChat(@RequestBody DefaultProvider r) {service.updateDefaultProvider(r);return Result.success(null);}
    @PutMapping("/default-embedding-provider") public Result<Void> defaultEmbedding(@RequestBody DefaultProvider r) {service.updateDefaultEmbeddingProvider(r);return Result.success(null);}
}
