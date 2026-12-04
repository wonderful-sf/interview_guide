package com.scnu.interview_guide.infrastructure.ai;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Java 与 Python AI 服务之间的内部调用鉴权配置。
 * 未配置令牌时保持本地无鉴权运行；一旦配置，双方都强制校验 X-Internal-Token。
 * 由 AuthConfig 的 @EnableConfigurationProperties 注册，便于 MVC 切片测试也拿到该 Bean。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.ai-service")
public class AiServiceProperties {
    private String internalToken = "";

    /** 统一去除首尾空白，与 Python configured_token() 的 strip() 对齐，避免 .env 空格导致双端 403 失配。 */
    public String trimmedToken() {
        return internalToken == null ? "" : internalToken.trim();
    }

    /** 令牌为空表示不启用内部鉴权，便于本地无配置启动。 */
    public boolean isTokenEnabled() {
        return !trimmedToken().isEmpty();
    }
}
