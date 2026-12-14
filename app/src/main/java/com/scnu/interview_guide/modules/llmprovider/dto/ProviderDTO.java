package com.scnu.interview_guide.modules.llmprovider.dto;

import jakarta.validation.constraints.*;

public record ProviderDTO(String id, String baseUrl, String maskedApiKey, String model,
                          double temperature, boolean defaultChatProvider) {
    public record CreateRequest(@NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,64}") String id,
                                @NotBlank @Size(max = 1000) String baseUrl, @NotBlank String apiKey,
                                @NotBlank @Size(max = 200) String model,
                                @DecimalMin("0") @DecimalMax("2") Double temperature) {}

    public record UpdateRequest(@Size(max = 1000) String baseUrl, String apiKey,
                                @Size(max = 200) String model,
                                @DecimalMin("0") @DecimalMax("2") Double temperature) {}

    public record DefaultProvider(@NotBlank String defaultProvider) {}

    public record RoutingSettings(String fastChatProviderId, String fallbackChatProviderId) {}

    public record EmbeddingDTO(String baseUrl, String maskedApiKey, String model, int dimensions) {}

    public record EmbeddingRequest(@NotBlank @Size(max = 1000) String baseUrl, String apiKey,
                                   @NotBlank @Size(max = 200) String model) {}

    public record TestResult(boolean success, String message, String model) {}
}
