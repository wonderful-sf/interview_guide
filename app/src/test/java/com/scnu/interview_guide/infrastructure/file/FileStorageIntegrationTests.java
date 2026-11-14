package com.scnu.interview_guide.infrastructure.file;

import com.scnu.interview_guide.common.config.S3Config;
import com.scnu.interview_guide.common.config.StorageConfigProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.nio.charset.StandardCharsets;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileStorageIntegrationTests {

    @Test
    @DisplayName("实际上传到 MinIO，通过文件 URL 读取正文并验证删除及重复删除")
    @EnabledIfSystemProperty(named = "storage.integration", matches = "true")
    void uploadToMinio() throws Exception {
        SpringApplication application = new SpringApplication(TestConfig.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        Path repository = Path.of(System.getProperty("user.dir")).getParent();
        try (var context = application.run("--springdotenv.directory=" + repository)) {
            FileStorageService service = context.getBean(FileStorageService.class);
            S3Client client = context.getBean(S3Client.class);
            String bucket = context.getBean(StorageConfigProperties.class).getBucket();
            byte[] content = "仅用于验证上传的临时简历正文".getBytes(StandardCharsets.UTF_8);
            MockMultipartFile file = new MockMultipartFile("file", "测试简历_" + UUID.randomUUID() + ".txt",
                    "text/plain", content);
            String key = service.uploadResume(file);
            try {
                assertThat(client.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(key).build())
                        .asByteArray()).isEqualTo(content);
                var metadata = client.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build());
                assertThat(metadata.contentLength()).isEqualTo(content.length);
                assertThat(metadata.contentType()).isEqualTo("text/plain");
                assertThat(key).endsWith("_CeShiJianLi_" + file.getOriginalFilename().substring(5));
                String url = service.getFileUrl(key);
                try (HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
                    var response = httpClient.send(HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
                    assertThat(response.statusCode()).isEqualTo(200);
                    assertThat(response.body()).isEqualTo(content);
                }
                service.deleteResume(key);
                assertThatThrownBy(() -> client.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build()))
                        .isInstanceOfSatisfying(S3Exception.class, error -> assertThat(error.statusCode()).isEqualTo(404));
                service.deleteResume(key);
            } finally {
                // 在验证被测删除方法之后兜底清理，避免 SDK 删除掩盖业务方法的错误。
                client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(StorageConfigProperties.class)
    @Import({S3Config.class, FileStorageService.class})
    static class TestConfig {
    }
}
