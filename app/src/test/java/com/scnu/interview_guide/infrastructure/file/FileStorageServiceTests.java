package com.scnu.interview_guide.infrastructure.file;

import com.scnu.interview_guide.common.config.StorageConfigProperties;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.function.BiFunction;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileStorageServiceTests {

    // S3Client 是接口，使用 JDK 代理模拟上传，不依赖本机 Java Agent 自附加。
    private BiFunction<PutObjectRequest, RequestBody, PutObjectResponse> upload;
    private Function<DeleteObjectRequest, DeleteObjectResponse> delete;
    private Function<GetObjectRequest, ResponseBytes<GetObjectResponse>> download;
    private final S3Client client = (S3Client) Proxy.newProxyInstance(S3Client.class.getClassLoader(),
            new Class<?>[]{S3Client.class}, (proxy, method, args) -> {
                if (method.getName().equals("putObject")) {
                    return upload.apply((PutObjectRequest) args[0], (RequestBody) args[1]);
                }
                if (method.getName().equals("deleteObject")) {
                    return delete.apply((DeleteObjectRequest) args[0]);
                }
                if (method.getName().equals("getObject")) {
                    return download.apply((GetObjectRequest) args[0]);
                }
                throw new UnsupportedOperationException(method.getName());
            });
    private final StorageConfigProperties properties = new StorageConfigProperties();
    private final FileStorageService service = new FileStorageService(client, properties);

    @Test
    void downloadUsesConfiguredBucketAndKey() {
        properties.setBucket("test-bucket");
        byte[] content = "文档原文件".getBytes(StandardCharsets.UTF_8);
        download = request -> {
            assertThat(request.bucket()).isEqualTo("test-bucket");
            assertThat(request.key()).isEqualTo("knowledgebase/doc.txt");
            return ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), content);
        };
        assertThat(service.downloadFile("knowledgebase/doc.txt")).isEqualTo(content);
    }

    @Test
    void downloadFailureIsSanitizedAndBlankKeysDoNotRequestStorage() {
        download = request -> { throw SdkClientException.create("sensitive-detail"); };
        for (String key : new String[]{null, "", " ", "knowledgebase/missing.txt"}) {
            assertThatThrownBy(() -> service.downloadFile(key)).isInstanceOfSatisfying(BusinessException.class,
                    error -> {
                        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.STORAGE_DOWNLOAD_FAILED);
                        assertThat(error.getMessage()).doesNotContain("sensitive-detail");
                    });
        }
    }

    @Test
    @DisplayName("删除只针对给定桶和文件键，空键不发送请求")
    void deleteSpecifiedObjectAndSkipEmptyKey() {
        properties.setBucket("test-bucket");
        int[] calls = {0};
        delete = request -> {
            calls[0]++;
            assertThat(request.bucket()).isEqualTo("test-bucket");
            assertThat(request.key()).isEqualTo("resumes/test.txt");
            return DeleteObjectResponse.builder().build();
        };
        service.deleteFile(null);
        service.deleteFile("");
        assertThat(calls[0]).isZero();
        service.deleteFile("resumes/test.txt");
        assertThat(calls[0]).isEqualTo(1);
    }

    @Test
    @DisplayName("删除的服务端和连接失败返回 4003，不回传底层异常消息")
    void translateDeleteFailures() {
        RuntimeException[] failures = {
                S3Exception.builder().statusCode(403).message("sensitive-detail").build(),
                SdkClientException.create("sensitive-detail")
        };
        for (RuntimeException failure : failures) {
            delete = request -> { throw failure; };
            assertThatThrownBy(() -> service.deleteFile("resumes/test.txt"))
                    .isInstanceOfSatisfying(BusinessException.class, error -> {
                        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.STORAGE_DELETE_FAILED);
                        assertThat(error.getMessage()).isEqualTo("文件删除失败");
                    });
        }
    }

    @Test
    @DisplayName("上传保留正文和元数据，生成安全文件键并关闭文件流")
    void uploadContentAndCloseStream() throws Exception {
        properties.setBucket("test-bucket");
        byte[] content = "测试简历正文".getBytes(StandardCharsets.UTF_8);
        TrackingInputStream stream = new TrackingInputStream(content);
        MockMultipartFile file = fileWithStream(stream, content);
        PutObjectRequest[] captured = new PutObjectRequest[1];
        upload = (request, body) -> {
            captured[0] = request;
            try {
                assertThat(body.contentStreamProvider().newStream().readAllBytes()).isEqualTo(content);
            } catch (IOException e) {
                throw new AssertionError(e);
            }
            return PutObjectResponse.builder().build();
        };

        String key = service.uploadFile(file, "resumes", file.getContentType());

        assertThat(key).matches("resumes/\\d{4}/\\d{2}/\\d{2}/[a-f0-9]{8}_JianLi_test.txt");
        assertThat(captured[0].bucket()).isEqualTo("test-bucket");
        assertThat(captured[0].key()).isEqualTo(key);
        assertThat(captured[0].contentType()).isEqualTo("text/plain");
        assertThat(captured[0].contentLength()).isEqualTo(content.length);
        assertThat(stream.closed).isTrue();
    }

    @Test
    @DisplayName("读取文件失败返回存储错误码，不回传底层异常消息")
    void translateReadFailure() {
        MockMultipartFile file = new MockMultipartFile("file", new byte[]{1}) {
            @Override
            public InputStream getInputStream() throws IOException {
                throw new IOException("sensitive-detail");
            }
        };
        assertThatThrownBy(() -> service.uploadFile(file, "resumes", file.getContentType()))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getErrorCode()).isEqualTo(ErrorCode.STORAGE_UPLOAD_FAILED);
                    assertThat(error.getMessage()).isEqualTo("文件读取失败");
                });
    }

    @Test
    @DisplayName("S3 拒绝和客户端连接失败均返回存储错误码，并释放文件流")
    void translateStorageFailuresAndCloseStream() throws Exception {
        RuntimeException[] failures = {
                S3Exception.builder().statusCode(403).message("sensitive-detail").build(),
                SdkClientException.create("sensitive-detail")
        };
        for (RuntimeException failure : failures) {
            TrackingInputStream stream = new TrackingInputStream(new byte[]{1});
            upload = (request, body) -> { throw failure; };
            assertThatThrownBy(() -> service.uploadFile(fileWithStream(stream, new byte[]{1}), "resumes", "text/plain"))
                    .isInstanceOfSatisfying(BusinessException.class, error -> {
                        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.STORAGE_UPLOAD_FAILED);
                        assertThat(error.getMessage()).isEqualTo("文件存储失败");
                    });
            assertThat(stream.closed).isTrue();
        }
    }

    private MockMultipartFile fileWithStream(InputStream stream, byte[] content) {
        return new MockMultipartFile("file", "简历 test.txt", "text/plain", content) {
            @Override
            public InputStream getInputStream() {
                return stream;
            }
        };
    }

    private static class TrackingInputStream extends ByteArrayInputStream {
        private boolean closed;

        TrackingInputStream(byte[] content) {
            super(content);
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }
    }
}
