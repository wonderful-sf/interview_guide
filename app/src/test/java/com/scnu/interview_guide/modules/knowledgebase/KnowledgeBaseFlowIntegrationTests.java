package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.service.AccountService;
import com.scnu.interview_guide.support.AuthenticatedHttp;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.*;

/** 仅对隔离 PostgreSQL/MinIO 运行；真实 HTTP/Tika/S3/数据库，无模型替身或模型请求。 */
@EnabledIfSystemProperty(named = "knowledgebase.flow.integration", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.auth.shared-workspace-enabled=true",
        "app.rate-limit.enabled=false",
        "app.knowledge-base.vectorization.enabled=false",
        "app.embedding.enabled=false",
        "app.resume.analysis.enabled=false", "app.interview.evaluation.enabled=false",
        "app.ai.api-key=test-ai-key", "app.ai.model=test-model",
        "app.storage.endpoint=http://127.0.0.1:${knowledgebase.test.storage-port}",
        "app.storage.access-key=kbtestadmin", "app.storage.secret-key=kbtestpassword",
        "app.storage.bucket=kb-stage-tests"})
class KnowledgeBaseFlowIntegrationTests {
    @LocalServerPort int port;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired S3Client s3;
    @Autowired AccountService testAccounts;
    private final AuthenticatedHttp http = new AuthenticatedHttp(() -> port, () -> testAccounts, AccountRole.ADMIN);
    private final AuthenticatedHttp candidateHttp = new AuthenticatedHttp(() -> port, () -> testAccounts);
    private final Set<Long> ids = ConcurrentHashMap.newKeySet();

    @BeforeEach void prepare() {
        assertThat(Integer.getInteger("knowledgebase.test.storage-port")).isNotNull().isNotEqualTo(9000);
        try { s3.headBucket(HeadBucketRequest.builder().bucket("kb-stage-tests").build()); }
        catch (NoSuchBucketException e) { s3.createBucket(CreateBucketRequest.builder().bucket("kb-stage-tests").build()); }
        catch (S3Exception e) {
            if (e.statusCode() != 404) throw e;
            s3.createBucket(CreateBucketRequest.builder().bucket("kb-stage-tests").build());
        }
    }

    @AfterEach void cleanup() throws Exception {
        for (Long id : ids) {
            if (jdbc.queryForObject("SELECT count(*) FROM knowledge_bases WHERE id=?", Long.class, id) > 0) {
                assertThat(request("DELETE", "/" + id, null).path("code").asInt()).isEqualTo(200);
            }
        }
    }

    @Test void uploadParseDuplicateDownloadAndDelete() throws Exception {
        byte[] bytes = ("# Java事务\n原子性、一致性、隔离性、持久性\n" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        var result = upload("Java笔记.md", bytes, " 自定义笔记 ", " Java ");
        assertThat(result.path("code").asInt()).isEqualTo(200);
        var data = result.path("data");
        long id = data.path("knowledgeBase").path("id").asLong();
        assertThat(data.path("enqueueAccepted").asBoolean()).isFalse();
        assertThat(data.path("knowledgeBase").path("vectorStatus").asText()).isEqualTo("NOT_INDEXED");
        assertThat(data.path("storage").path("fileKey").asText()).startsWith("knowledgebase/");
        assertThat(jdbc.queryForObject("SELECT document_text FROM knowledge_bases WHERE id=?", String.class, id))
                .contains("原子性、一致性、隔离性、持久性");
        assertThat(jdbc.queryForObject("SELECT text_length=length(document_text) FROM knowledge_bases WHERE id=?", Boolean.class, id)).isTrue();
        var duplicate = upload("other.md", bytes, "覆盖名字", "覆盖分类").path("data");
        assertThat(duplicate.path("duplicate").asBoolean()).isTrue();
        assertThat(duplicate.path("knowledgeBase").path("id").asLong()).isEqualTo(id);
        var detail = request("GET", "/" + id, null).path("data");
        assertThat(detail.path("name").asText()).isEqualTo("自定义笔记");
        assertThat(detail.path("category").asText()).isEqualTo("Java");
        assertThat(detail.path("accessCount").asInt()).isEqualTo(2);
        assertThat(detail.has("documentText")).isFalse();
        assertThat(detail.path("chunkCount").asInt()).isZero();
        var download = http.send(HttpRequest.newBuilder(uri("/" + id + "/download")).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(download.body()).isEqualTo(bytes);
        assertThat(download.headers().firstValue("content-disposition").orElse("")).contains("filename*=UTF-8''Java");
        String key = data.path("storage").path("fileKey").asText();
        assertThat(request("DELETE", "/" + id, null).path("code").asInt()).isEqualTo(200);
        assertThat(request("GET", "/" + id, null).path("code").asInt()).isEqualTo(6001);
        assertThatThrownBy(() -> s3.headObject(HeadObjectRequest.builder().bucket("kb-stage-tests").key(key).build()))
                .isInstanceOf(S3Exception.class).satisfies(e -> assertThat(((S3Exception) e).statusCode()).isEqualTo(404));
    }

    @Test void categorySearchSortingStatsAndNoEmbeddingEndpoints() throws Exception {
        long first = uploadId("Spring_100%.txt", "spring事务 " + UUID.randomUUID(), null, "后端");
        long second = uploadId("Redis.txt", "redis持久化数据 " + UUID.randomUUID(), null, null);
        var categories = request("GET", "/categories", null).path("data");
        assertThat(categories.toString()).contains("后端");
        assertThat(containsId(request("GET", "/category/" + encode("后端"), null).path("data"), first)).isTrue();
        assertThat(containsId(request("GET", "/uncategorized", null).path("data"), second)).isTrue();
        assertThat(request("PUT", "/" + first + "/category", "{\"category\":null}").path("code").asInt()).isEqualTo(200);
        assertThat(containsId(request("GET", "/uncategorized", null).path("data"), first)).isTrue();
        assertThat(request("GET", "/search?keyword=" + encode("_100%"), null).path("data").size()).isEqualTo(1);
        assertThat(request("GET", "/search?keyword='OR'1'='1", null).path("data").size()).isZero();
        assertThat(containsId(request("GET", "/list?sortBy=size&vectorStatus=NOT_INDEXED", null).path("data"), first)).isTrue();
        assertThat(request("GET", "/list?vectorStatus=INVALID", null).path("code").asInt()).isEqualTo(400);
        var stats = request("GET", "/stats", null).path("data");
        assertThat(stats.path("totalCount").asLong()).isGreaterThanOrEqualTo(2);
        assertThat(stats.path("totalQuestionCount").asLong()).isZero();
        assertThat(stats.path("completedCount").asLong()).isZero();
        assertThat(stats.path("processingCount").asLong()).isZero();
        assertThat(request("PUT", "/" + first + "/category", "{\"category\":\"" + "x".repeat(101) + "\"}").path("code").asInt()).isEqualTo(400);
        assertThat(request("POST", "/" + first + "/revectorize", "{}").path("code").asInt()).isEqualTo(400);
        assertThat(request("POST", "/query", "{}").path("code").asInt()).isEqualTo(400);
        assertThat(request("POST", "/query", "{\"knowledgeBaseIds\":[" + first + "],\"question\":\"事务\"}")
                .path("message").asText()).contains("Embedding");
    }

    @Test void rejectsUnsupportedBlankScannedAndMissingDocuments() throws Exception {
        assertThat(upload("fake.pdf", "<html><body>fake</body></html>".getBytes(), null, null).path("code").asInt()).isEqualTo(400);
        assertThat(upload("empty.txt", new byte[0], null, null).path("code").asInt()).isEqualTo(400);
        assertThat(upload("blank.txt", "  \n  ".getBytes(), null, null).path("code").asInt()).isEqualTo(6002);
        byte[] pdf;
        try (var out = new ByteArrayOutputStream()) {
            try (var doc = new com.itextpdf.kernel.pdf.PdfDocument(new com.itextpdf.kernel.pdf.PdfWriter(out))) { doc.addNewPage(); }
            pdf = out.toByteArray();
        }
        assertThat(upload("scanned.pdf", pdf, null, null).path("code").asInt()).isEqualTo(6002);
        assertThat(request("GET", "/9223372036854775807/download", null).path("code").asInt()).isEqualTo(6001);
    }

    @Test void concurrentIdenticalUploadsKeepOneRecordAndOneObject() throws Exception {
        byte[] bytes = ("并发知识库去重 " + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<JsonNode> call = () -> { start.await(); return upload("并发.txt", bytes, null, null); };
            var a = executor.submit(call); var b = executor.submit(call); start.countDown();
            var first = a.get(30, TimeUnit.SECONDS); var second = b.get(30, TimeUnit.SECONDS);
            assertThat(first.path("code").asInt()).isEqualTo(200);
            assertThat(second.path("code").asInt()).isEqualTo(200);
            long id = first.path("data").path("knowledgeBase").path("id").asLong();
            assertThat(second.path("data").path("knowledgeBase").path("id").asLong()).isEqualTo(id);
            assertThat(first.path("data").path("duplicate").asBoolean() ^ second.path("data").path("duplicate").asBoolean()).isTrue();
            assertThat(jdbc.queryForObject("SELECT access_count FROM knowledge_bases WHERE id=?", Integer.class, id)).isEqualTo(2);
            assertThat(s3.listObjectsV2(ListObjectsV2Request.builder().bucket("kb-stage-tests").build()).keyCount())
                    .isEqualTo(jdbc.queryForObject("SELECT count(*) FROM knowledge_bases", Integer.class));
        }
    }

    @Test void knowledgeDocumentOver10MbIsAcceptedWhileResumeLimitRemains10Mb() throws Exception {
        byte[] bytes;
        try (var out = new ByteArrayOutputStream()) {
            try (var doc = new com.itextpdf.layout.Document(new com.itextpdf.kernel.pdf.PdfDocument(new com.itextpdf.kernel.pdf.PdfWriter(out)))) {
                doc.add(new com.itextpdf.layout.element.Paragraph("Knowledge Base PDF " + UUID.randomUUID()));
            }
            bytes = Arrays.copyOf(out.toByteArray(), 11 * 1024 * 1024);
            Arrays.fill(bytes, out.size(), bytes.length, (byte) ' ');
        }
        assertThat(upload("large.pdf", bytes, null, null).path("code").asInt()).isEqualTo(200);
        var response = uploadTo("/api/resumes/upload", "large.pdf", bytes, null, null);
        assertThat(response.path("code").asInt()).isEqualTo(400);
    }

    private boolean containsId(JsonNode array, long id) {
        for (var node : array) if (node.path("id").asLong() == id) return true;
        return false;
    }

    private long uploadId(String filename, String text, String name, String category) throws Exception {
        var response = upload(filename, text.getBytes(StandardCharsets.UTF_8), name, category);
        assertThat(response.path("code").asInt()).isEqualTo(200);
        return response.path("data").path("knowledgeBase").path("id").asLong();
    }

    private JsonNode upload(String filename, byte[] bytes, String name, String category) throws Exception {
        var response = uploadTo("/api/knowledgebase/upload", filename, bytes, name, category);
        long id = response.path("data").path("knowledgeBase").path("id").asLong();
        if (id > 0) ids.add(id);
        return response;
    }

    private JsonNode uploadTo(String path, String filename, byte[] bytes, String name, String category) throws Exception {
        String boundary = "kb-" + UUID.randomUUID();
        var out = new ByteArrayOutputStream();
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + filename
                + "\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(bytes); out.write("\r\n".getBytes());
        if (name != null) out.write(part(boundary, "name", name));
        if (category != null) out.write(part(boundary, "category", category));
        out.write(("--" + boundary + "--\r\n").getBytes());
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build();
        var client = path.startsWith("/api/resumes/") ? candidateHttp : http;
        return mapper.readTree(client.send(request, HttpResponse.BodyHandlers.ofString()).body());
    }

    private byte[] part(String boundary, String name, String value) {
        return ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    private JsonNode request(String method, String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(uri(path));
        if (body != null) request.header("Content-Type", "application/json");
        return mapper.readTree(http.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString()).body());
    }

    private URI uri(String path) { return URI.create("http://127.0.0.1:" + port + "/api/knowledgebase" + path); }
    private String encode(String text) { return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20"); }
}
