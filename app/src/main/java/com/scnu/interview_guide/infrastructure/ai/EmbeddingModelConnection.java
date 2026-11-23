package com.scnu.interview_guide.infrastructure.ai;

/** Java 在本次内部请求中使用的向量模型连接。 */
public record EmbeddingModelConnection(String baseUrl, String model, String apiKey, int dimensions) {
    @Override
    public String toString() {
        return "EmbeddingModelConnection[redacted]";
    }
}
