package com.scnu.interview_guide.infrastructure.ai;

/** Java 在本次内部请求中使用的文字模型连接。 */
public record ChatModelConnection(String baseUrl, String model, String apiKey, double temperature) {
    @Override
    public String toString() {
        return "ChatModelConnection[redacted]";
    }
}
