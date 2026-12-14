package com.scnu.interview_guide.modules.llmprovider;

import com.scnu.interview_guide.common.annotation.RateLimit;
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
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 30)
    @GetMapping("/list") public Result<List<ProviderDTO>> list() {return Result.success(service.listProviders());}
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 30)
    @GetMapping("/{id}") public Result<ProviderDTO> get(@PathVariable String id) {return Result.success(service.getProvider(id));}
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 5)
    @PostMapping public Result<Void> create(@Valid @RequestBody CreateRequest r) {service.createProvider(r);return Result.success(null);}
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 5)
    @PutMapping("/{id}") public Result<Void> update(@PathVariable String id,@Valid @RequestBody UpdateRequest r) {service.updateProvider(id,r);return Result.success(null);}
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 5)
    @DeleteMapping("/{id}") public Result<Void> delete(@PathVariable String id) {service.deleteProvider(id);return Result.success(null);}
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 10)
    @PostMapping("/{id}/test") public Result<TestResult> test(@PathVariable String id) {return Result.success(service.testProvider(id));}
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 5)
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 30)
    @GetMapping("/default-provider") public Result<DefaultProvider> defaults() {return Result.success(service.getDefaultProvider());}
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 5)
    @PutMapping("/default-provider") public Result<Void> defaultChat(@Valid @RequestBody DefaultProvider r) {service.updateDefaultProvider(r);return Result.success(null);}

    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 30)
    @GetMapping("/routing") public Result<RoutingSettings> routing() { return Result.success(service.getRoutingSettings()); }

    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 5)
    @PutMapping("/routing") public Result<Void> saveRouting(@RequestBody RoutingSettings r) { service.saveRoutingSettings(r); return Result.success(null); }

    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 30)
    @GetMapping("/embedding/config")
    public Result<EmbeddingDTO> embedding() { return Result.success(service.getEmbedding()); }

    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 5)
    @PutMapping("/embedding/config")
    public Result<Void> saveEmbedding(@Valid @RequestBody EmbeddingRequest request) {
        service.saveEmbedding(request);
        return Result.success();
    }

    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 10)
    @PostMapping("/embedding/config/test")
    public Result<TestResult> testEmbedding() { return Result.success(service.testEmbedding()); }
}
