package com.scnu.interview_guide.modules.llmprovider.dto;

import jakarta.validation.constraints.*;

public record ProviderDTO(String id,String baseUrl,String maskedApiKey,String model,String embeddingModel,
        Integer embeddingDimensions,boolean supportsEmbedding,Double temperature,
        boolean defaultChatProvider,boolean defaultEmbeddingProvider) {
    public record CreateRequest(@NotBlank @Pattern(regexp="[A-Za-z0-9_-]{1,64}") String id,
            @NotBlank @Size(max=1000) String baseUrl,@NotBlank String apiKey,
            @NotBlank @Size(max=200) String model,@Size(max=200) String embeddingModel,
            @Min(1) Integer embeddingDimensions,Boolean supportsEmbedding,@DecimalMin("0") @DecimalMax("2") Double temperature) {}
    public record UpdateRequest(@Size(max=1000) String baseUrl,String apiKey,@Size(max=200) String model,
            @Size(max=200) String embeddingModel,@Min(1) Integer embeddingDimensions,
            Boolean supportsEmbedding,@DecimalMin("0") @DecimalMax("2") Double temperature) {}
    public record DefaultProvider(String defaultProvider,String defaultEmbeddingProvider) {}
    public record TestResult(boolean success,String message,String model) {}
}
