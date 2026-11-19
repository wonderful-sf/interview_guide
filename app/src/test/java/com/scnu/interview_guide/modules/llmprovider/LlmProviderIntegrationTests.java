package com.scnu.interview_guide.modules.llmprovider;

import com.scnu.interview_guide.modules.auth.service.AccountService;
import com.scnu.interview_guide.support.AuthenticatedHttp;
import com.scnu.interview_guide.common.ai.*;
import com.scnu.interview_guide.modules.llmprovider.service.*;
import com.scnu.interview_guide.modules.llmprovider.dto.ProviderDTO.*;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import com.scnu.interview_guide.modules.knowledgebase.service.*;
import com.scnu.interview_guide.modules.interview.service.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import tools.jackson.databind.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

/** 真实HTTP/数据库/pgvector及SDK请求；本地HTTP替身捕获模型与认证，绝不访问付费服务。 */
@EnabledIfSystemProperty(named="provider.integration",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "app.auth.shared-workspace-enabled=true",
        "app.rate-limit.enabled=false",
        "app.resume.analysis.enabled=false","app.interview.evaluation.enabled=false",
        "app.knowledge-base.vectorization.enabled=false","app.knowledge-base.question-generation.enabled=false",
        "app.storage.access-key=test-storage","app.storage.secret-key=test-storage","app.ai.config-encryption-key=provider-test-only-key"})
class LlmProviderIntegrationTests {
    static HttpServer server;
    static final ObjectMapper JSON=new ObjectMapper();
    static final List<JsonNode> requests=new CopyOnWriteArrayList<>();
    static volatile CountDownLatch embeddingStarted=new CountDownLatch(0),embeddingRelease=new CountDownLatch(0);
    static String base;
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());server.createContext("/v1/", exchange -> {
            try {
                var body=JSON.readTree(exchange.getRequestBody().readAllBytes());requests.add(body);
                String model=body.path("model").asText();byte[] response;
                if(exchange.getRequestURI().getPath().endsWith("embeddings")) {
                    embeddingStarted.countDown();if(!embeddingRelease.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
                    var data=new ArrayList<Map<String,Object>>();
                    for(int i=0;i<body.path("input").size();i++) {float[] v=new float[1024];v[0]=1;data.add(Map.of("object","embedding","index",i,"embedding",v));}
                    response=JSON.writeValueAsBytes(Map.of("model",model,"object","list","data",data,"usage",Map.of("prompt_tokens",1,"total_tokens",1)));
                } else if(model.equals("bad-model")) {
                    response="private-upstream-key-should-not-leak".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(401,response.length);exchange.getResponseBody().write(response);return;
                } else if(body.path("stream").asBoolean()) {
                    response=("data: "+JSON.writeValueAsString(Map.of("id","stream","created",1,"model",model,"object","chat.completion.chunk",
                            "choices",List.of(Map.of("index",0,"delta",Map.of("role","assistant","content",model)))))+"\n\ndata: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type","text/event-stream");
                } else {
                    String messages=body.path("messages").toString();
                    String content=messages.contains("answer") ? "{\"answer\":\""+model+"\"}":model;
                    if(messages.contains("questionEvaluations")) content="{\"overallFeedback\":\"本地评估\",\"strengths\":[\"清楚\"],\"improvements\":[\"补充边界\"],\"questionEvaluations\":[{\"questionIndex\":0,\"score\":75,\"feedback\":\"回答正确\",\"referenceAnswer\":\"替身答案\",\"keyPoints\":[\"要点\"]}]}";
                    else if(messages.contains("questions")) content="{\"questions\":[{\"category\":\"事务\",\"question\":\"请解释事务原子性\",\"referenceAnswer\":\"全部成功或全部失败\",\"keyPoints\":[\"原子性\"],\"scoringRubric\":\"答出要点\",\"followUps\":[]}]}";
                    response=JSON.writeValueAsBytes(Map.of("id","provider-test","created",1,"object","chat.completion","model",model,
                            "choices",List.of(Map.of("index",0,"message",Map.of("role","assistant","content",content),"finish_reason","stop"))));
                }
                if(!body.path("stream").asBoolean()) exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(200,response.length);exchange.getResponseBody().write(response);
            } catch(InterruptedException error) {Thread.currentThread().interrupt();}
            finally {exchange.close();}
        });server.start();base="http://127.0.0.1:"+server.getAddress().getPort()+"/v1";
        r.add("app.ai.providers-enabled",() -> true);r.add("app.ai.base-url",() -> base);r.add("app.ai.api-key",() -> "test-environment");r.add("app.ai.model",() -> "environment-model");
        r.add("app.embedding.enabled",() -> true);r.add("app.embedding.base-url",() -> base);r.add("app.embedding.api-key",() -> "test-embedding");r.add("app.embedding.model",() -> "environment-vector");r.add("app.embedding.dimensions",() -> 1024);
    }
    @LocalServerPort int port;
    @Autowired LlmProviderConfigService config;
    @Autowired LlmProviderRegistry registry;
    @Autowired @Qualifier("chatClient") ChatClient chat;
    @Autowired EmbeddingModel embedding;
    @Autowired VectorStore vectors;
    @Autowired KnowledgeBaseVectorService search;
    @Autowired KnowledgeBasePersistenceService documents;
    @Autowired InterviewPersistenceService interviews;
    @Autowired AnswerEvaluationService evaluation;
    @Autowired QuestionGenerationService generationSubmission;
    @Autowired QuestionGenerationProperties generationProperties;
    @Autowired com.scnu.interview_guide.modules.knowledgebase.listener.QuestionGenStreamConsumer generationConsumer;
    @Autowired org.springframework.data.redis.core.StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountService testAccounts;
    private final AuthenticatedHttp http = new AuthenticatedHttp(() -> port, () -> testAccounts);
    private final List<Long> kbIds=new ArrayList<>();
    @BeforeEach void setup() {
        assertThat(System.getProperty("spring.datasource.url")).contains(":55439/");
        assertThat(System.getProperty("spring.data.redis.port")).isEqualTo("16389");
        requests.clear();embeddingStarted=new CountDownLatch(0);embeddingRelease=new CountDownLatch(0);
        // 测试重跑复用隔离库时，仅刷新测试自身的导入种子，避免访问上次已关闭的随机端口。
        jdbc.update("UPDATE llm_providers SET base_url=? WHERE id IN ('environment-chat','environment-embedding')",base);
        registry.reload();
    }
    @AfterEach void cleanup() {
        embeddingRelease.countDown();
        generationConsumer.stop();generationProperties.setEnabled(false);
        redis.delete(com.scnu.interview_guide.common.constant.AsyncTaskStreamConstants.KB_QUESTION_GEN_STREAM_KEY);
        jdbc.update("UPDATE llm_global_settings SET default_chat_provider_id='environment-chat',default_embedding_provider_id='environment-embedding' WHERE id=1");
        for(Long id:kbIds) documents.deleteRecord(id);
        jdbc.update("DELETE FROM llm_providers WHERE id LIKE 'test-%'");registry.reload();
    }
    @AfterAll static void stop() {if(server!=null) server.stop(0);}

    @Test void httpCrudMasksAndEncryptsKeysAndPartialUpdatePreservesSecret() throws Exception {
        var body=Map.of("id","test-crud","baseUrl",base,"apiKey","test-provider-key","model","model-A");
        assertThat(api("POST","",body).path("code").asInt()).isEqualTo(200);
        assertThat(api("POST","",body).path("code").asInt()).isEqualTo(11002);
        String cipher=jdbc.queryForObject("SELECT api_key_ciphertext FROM llm_providers WHERE id='test-crud'",String.class);
        assertThat(cipher).doesNotContain("test-provider-key");
        String result=api("GET","/test-crud",null).toString();assertThat(result).contains("********").doesNotContain("test-provider-key",cipher,"apiKeyNonce");
        assertThat(api("PUT","/test-crud",Map.of("model","model-B")).path("code").asInt()).isEqualTo(200);
        assertThat(config.testProvider("test-crud").success()).isTrue();
        assertThat(api("PUT","/test-crud",Map.of("apiKey"," ")).path("code").asInt()).isEqualTo(400);
        assertThat(api("DELETE","/test-crud",null).path("code").asInt()).isEqualTo(200);
        assertThat(api("GET","/test-crud",null).path("code").asInt()).isEqualTo(11001);
    }

    @Test void defaultsRouteSyncEntityAndStreamingAndExplicitSelection() throws Exception {
        create("test-A","model-A",false);create("test-B","model-B",false);
        assertThat(api("PUT","/default-provider",Map.of("defaultProvider","test-A")).path("code").asInt()).isEqualTo(200);
        assertThat(chat.prompt().user("hello").call().content()).isEqualTo("model-A");
        record Answer(String answer) {}
        assertThat(chat.prompt().user("give answer").call().entity(Answer.class).answer()).isEqualTo("model-A");
        assertThat(registry.select("test-B",chat).prompt().user("hello").call().content()).isEqualTo("model-B");
        config.updateDefaultProvider(new DefaultProvider("test-B",null));
        assertThat(chat.prompt().user("hello").stream().content().collectList().block()).containsExactly("model-B");
        assertThat(api("DELETE","/test-B",null).path("code").asInt()).isEqualTo(11007);
        config.updateProvider("test-B",new UpdateRequest(null,null,"model-C",null,null,null,null));
        assertThat(chat.prompt().user("hello").call().content()).isEqualTo("model-C");
        registry.reload();assertThat(chat.prompt().user("hello").call().content()).isEqualTo("model-C");
        assertThat(api("PUT","/default-provider",Map.of("defaultProvider","missing")).path("code").asInt()).isEqualTo(11001);
    }

    @Test void validatesUrlsEmbeddingDimensionAndSanitizesConnectivityErrors() throws Exception {
        for(String url:List.of("file:///tmp/test","http://secret@localhost/v1","http://localhost/v1?key=secret")) {
            assertThat(api("POST","",Map.of("id","test-invalid","baseUrl",url,"apiKey","test-key","model","model")).path("code").asInt()).isEqualTo(400);
        }
        assertThat(api("POST","",Map.of("id","test-invalid","baseUrl",base,"apiKey","test-key","model","model","supportsEmbedding",true,"embeddingModel","embed","embeddingDimensions",2048)).path("code").asInt()).isEqualTo(400);
        create("test-bad","bad-model",false);
        var result=api("POST","/test-bad/test",null);assertThat(result.path("data").path("success").asBoolean()).isFalse();
        assertThat(result.toString()).contains("HTTP 401").doesNotContain("private-upstream-key","test-provider-key");
        assertThat(api("PUT","/default-embedding-provider",Map.of("defaultEmbeddingProvider","test-bad")).path("code").asInt()).isEqualTo(400);
    }

    @Test void explicitInterviewProviderSurvivesPersistenceAndDrivesEvaluation() {
        create("test-evaluate","evaluation-model",false);
        var question=com.scnu.interview_guide.modules.interview.dto.InterviewQuestionDTO.fromQuestionBank(0,"事务问题","MYSQL","MySQL","事务",
                "题库标准答案",List.of("原子性"),"按要点评分","来源");
        var session=interviews.createFromQuestions(List.of(question),"knowledge-base","mid",9999L,"MySQL","test-evaluate");
        try {
            assertThat(interviews.require(session.getSessionId()).getLlmProvider()).isEqualTo("test-evaluate");
            var report=evaluation.evaluateInterview(session.getSessionId(),"",List.of(question),"knowledge-base",session.getLlmProvider());
            assertThat(requests.getLast().path("model").asText()).isEqualTo("evaluation-model");
            assertThat(report.referenceAnswers().getFirst().referenceAnswer()).isEqualTo("题库标准答案");
        } finally {interviews.delete(session.getSessionId());}
    }

    @Test void queuedQuestionGenerationKeepsExplicitModelSelection() throws Exception {
        create("test-generate","generation-model",false);long id=document();
        vectors.add(List.of(new Document("事务笔记",Map.of("kb_id",Long.toString(id)))));
        jdbc.update("UPDATE knowledge_bases SET vector_status='COMPLETED' WHERE id=?",id);
        generationProperties.setEnabled(true);generationConsumer.start();
        var submitted=generationSubmission.submit(id,new com.scnu.interview_guide.modules.knowledgebase.dto.QuestionBankDTO.GenerateRequest("mid",1,0,1,"test-generate"));
        assertThat(submitted.questionGenConfig().llmProvider()).isEqualTo("test-generate");
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
        while(!generationSubmission.getStatus(id).questionGenStatus().equals("COMPLETED") && System.nanoTime()<until) Thread.sleep(30);
        assertThat(generationSubmission.getStatus(id).questionGenStatus()).isEqualTo("COMPLETED");
        assertThat(requests.stream().filter(r -> r.path("messages").isArray()).map(r -> r.path("model").asText())).containsExactly("generation-model");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM knowledge_base_questions WHERE knowledge_base_id=?",Integer.class,id)).isEqualTo(1);
    }

    @Test void switchingEmbeddingInvalidatesFormalVectorsAndRejectsBusyTasks() throws Exception {
        create("test-vector","model-vector",true);long id=document();
        vectors.add(List.of(new Document("事务笔记",Map.of("kb_id",Long.toString(id)))));
        jdbc.update("UPDATE knowledge_bases SET vector_status='COMPLETED',chunk_count=1 WHERE id=?",id);
        assertThat(search.similaritySearch("事务",List.of(id),3,0.2)).hasSize(1);
        config.updateDefaultEmbeddingProvider(new DefaultProvider(null,"test-vector"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM vector_store",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT vector_status FROM knowledge_bases WHERE id=?",String.class,id)).isEqualTo("NOT_INDEXED");
        assertThat(embedding.embed("hello")).hasSize(1024);assertThat(requests.getLast().path("model").asText()).isEqualTo("vector-test-vector");
        jdbc.update("UPDATE knowledge_bases SET vector_status='PENDING' WHERE id=?",id);
        assertThat(api("PUT","/default-embedding-provider",Map.of("defaultEmbeddingProvider","environment-embedding")).path("code").asInt()).isEqualTo(400);
        assertThat(config.getDefaultProvider().defaultEmbeddingProvider()).isEqualTo("test-vector");
    }

    @Test void switchWaitsForWholeQueryBeforeInvalidatingOldSpace() throws Exception {
        create("test-vector","model-vector",true);long id=document();
        vectors.add(List.of(new Document("事务笔记",Map.of("kb_id",Long.toString(id)))));
        jdbc.update("UPDATE knowledge_bases SET vector_status='COMPLETED' WHERE id=?",id);
        embeddingStarted=new CountDownLatch(1);embeddingRelease=new CountDownLatch(1);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var query=executor.submit(() -> search.similaritySearch("事务",List.of(id),2,0.2));
            assertThat(embeddingStarted.await(5,TimeUnit.SECONDS)).isTrue();
            var switchStarted=new CountDownLatch(1);
            var change=executor.submit(() -> {switchStarted.countDown();config.updateDefaultEmbeddingProvider(new DefaultProvider(null,"test-vector"));});
            assertThat(switchStarted.await(2,TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> change.get(150,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            embeddingRelease.countDown();assertThat(query.get(5,TimeUnit.SECONDS)).hasSize(1);change.get(5,TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM vector_store",Integer.class)).isZero();
        }
    }

    private void create(String id,String model,boolean vector) {config.createProvider(new CreateRequest(id,base,"test-provider-key",model,vector ? "vector-"+id:null,1024,vector,0.2));}
    private long document() {var e=new KnowledgeBaseEntity();e.setFileHash(UUID.randomUUID().toString());e.setName("provider test");e.setOriginalFilename("test.txt");e.setFileSize(1L);e.setContentType("text/plain");e.setStorageKey("test");e.setStorageUrl("http://test.invalid");e.setDocumentText("事务笔记");e.setTextLength(4);documents.save(e);kbIds.add(e.getId());return e.getId();}
    private JsonNode api(String method,String suffix,Object body) throws Exception {var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/llm-provider"+suffix)).header("Content-Type","application/json");b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));return JSON.readTree(http.send(b.build(),HttpResponse.BodyHandlers.ofString()).body());}
}
