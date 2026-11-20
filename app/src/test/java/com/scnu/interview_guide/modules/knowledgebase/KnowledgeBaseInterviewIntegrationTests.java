package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.modules.auth.service.AccountService;
import com.scnu.interview_guide.support.AuthenticatedHttp;
import com.scnu.interview_guide.modules.interview.InterviewTestAiConfig;
import com.scnu.interview_guide.modules.interview.listener.EvaluateStreamConsumer;
import com.scnu.interview_guide.modules.interview.service.*;
import com.scnu.interview_guide.modules.knowledgebase.dto.QuestionBankDTO.*;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import com.scnu.interview_guide.modules.knowledgebase.service.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.*;

import java.net.*;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

/** 真实HTTP、数据库和Redis验证题库抽题到文字面试报告；模型仅用本地ChatModel。 */
@EnabledIfSystemProperty(named="knowledgebase.interview.integration",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "app.auth.shared-workspace-enabled=true",
        "app.rate-limit.enabled=false",
        "app.resume.analysis.enabled=false","app.interview.evaluation.enabled=false","app.embedding.enabled=false",
        "app.knowledge-base.question-generation.enabled=false","app.knowledge-base.vectorization.enabled=false",
        "app.ai.api-key=test-ai-key","app.ai.model=test-model",
        "app.storage.access-key=test-access","app.storage.secret-key=test-secret"})
@Import(InterviewTestAiConfig.class)
class KnowledgeBaseInterviewIntegrationTests {
    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired KnowledgeBasePersistenceService documents;
    @Autowired KnowledgeBaseQuestionService bank;
    @Autowired InterviewPersistenceService persistence;
    @Autowired InterviewTestAiConfig.State ai;
    @Autowired EvaluateStreamConsumer consumer;
    @Autowired InterviewEvaluationProperties evaluationProperties;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountService testAccounts;
    private final AuthenticatedHttp http = new AuthenticatedHttp(() -> port, () -> testAccounts);
    private final List<Long> documentIds=new ArrayList<>();
    private final List<String> sessionIds=new ArrayList<>();

    @BeforeEach void setup() {
        assertThat(System.getProperty("spring.datasource.url")).contains(":55439/");
        assertThat(System.getProperty("spring.data.redis.port")).isIn("16389","56389");
        ai.questionCalls.set(0);ai.evaluationCalls.set(0);ai.evaluationPrompt.set(null);ai.failEvaluation.set(false);
        ai.started=new CountDownLatch(0);ai.release=new CountDownLatch(0);
    }

    @AfterEach void cleanup() {
        ai.release.countDown();consumer.stop();evaluationProperties.setEnabled(false);
        for(String id:sessionIds) if(persistence.find(id).isPresent()) persistence.delete(id);
        for(Long id:documentIds) if(jdbc.queryForObject("SELECT count(*) FROM knowledge_bases WHERE id=?",Integer.class,id)>0) documents.deleteRecord(id);
        redis.delete("interview:evaluate:tasks");
        sessionIds.forEach(id -> redis.delete("interview:questions:"+id));
    }

    @Test void capacityCombinesStatusDifficultyCategoryAndUsableFollowUps() throws Exception {
        long kb=document();long other=document();
        add(kb,"Redis","A","mid",2,QuestionStatus.ACTIVE);add(kb,"Redis","B","mid",1,QuestionStatus.ACTIVE);
        add(kb,"Redis","C","mid",0,QuestionStatus.ACTIVE);add(kb,"JVM","D","mid",5,QuestionStatus.ACTIVE);
        for(var status:List.of(QuestionStatus.DRAFT,QuestionStatus.ARCHIVED,QuestionStatus.STALE)) add(kb,"Redis",status.name(),"mid",5,status);
        add(kb,"Redis","初级","junior",5,QuestionStatus.ACTIVE);add(other,"Redis","别库","mid",5,QuestionStatus.ACTIVE);
        var result=api("GET","/api/knowledgebase/"+kb+"/interview-capacity?category=Redis&difficulty=mid&mainQuestionCount=2",null).path("data");
        assertThat(result.path("categories").size()).isEqualTo(2);
        assertThat(result.path("categories").get(0).path("category").asText()).isEqualTo("Redis");
        assertThat(result.path("categories").get(0).path("availableQuestionCount").asInt()).isEqualTo(3);
        var options=result.path("followUpOptions");assertThat(options.size()).isEqualTo(6);
        assertThat(options.get(0).path("availableQuestionCount").asInt()).isEqualTo(3);
        assertThat(options.get(1).path("availableQuestionCount").asInt()).isEqualTo(2);
        assertThat(options.get(1).path("selectable").asBoolean()).isTrue();
        assertThat(options.get(2).path("availableQuestionCount").asInt()).isEqualTo(1);
        assertThat(options.get(2).path("selectable").asBoolean()).isFalse();
        assertThat(ai.questionCalls).hasValue(0);assertThat(ai.evaluationCalls).hasValue(0);
    }

    @Test void strictCreationBuildsContinuousIndexesAndCorrectFollowUpParentsWithoutAi() throws Exception {
        long kb=document();add(kb,"Redis","A","mid",3,QuestionStatus.ACTIVE);add(kb,"Redis","B","mid",3,QuestionStatus.ACTIVE);
        add(kb,"JVM","不能抽到","mid",5,QuestionStatus.ACTIVE);
        var created=create(kb,"Redis",2,2);var questions=created.path("questions");
        assertThat(created.path("totalQuestions").asInt()).isEqualTo(6);
        assertThat(created.path("knowledgeBaseId").asLong()).isEqualTo(kb);assertThat(created.path("interviewCategory").asText()).isEqualTo("Redis");
        Set<String> mains=new HashSet<>();
        for(int i=0;i<6;i++) {
            var q=questions.get(i);assertThat(q.path("questionIndex").asInt()).isEqualTo(i);
            assertThat(q.path("category").asText()).isEqualTo("Redis");
            if(i%3==0){assertThat(q.path("isFollowUp").asBoolean()).isFalse();mains.add(q.path("question").asText());}
            else {assertThat(q.path("isFollowUp").asBoolean()).isTrue();assertThat(q.path("parentQuestionIndex").asInt()).isEqualTo(i/3*3);
                assertThat(q.path("question").asText()).startsWith(questions.get(i/3*3).path("question").asText()+"追问");}
            assertThat(q.path("referenceAnswer").asText()).contains("题库参考答案");
        }
        assertThat(mains).containsExactlyInAnyOrder("A","B");assertThat(ai.questionCalls).hasValue(0);
    }

    @Test void emptyFollowUpsDoNotCountAndCapacityIsRecheckedAtCreation() throws Exception {
        long kb=document();var q=add(kb,"Redis","A","mid",1,QuestionStatus.ACTIVE);
        assertThat(api("GET","/api/knowledgebase/"+kb+"/interview-capacity?mainQuestionCount=1",null).path("data").path("followUpOptions").get(1).path("selectable").asBoolean()).isTrue();
        bank.updateStatus(q.id(),QuestionStatus.ARCHIVED);
        assertThat(api("POST","/api/knowledgebase-interviews/sessions",request(kb,"Redis",1,1)).path("code").asInt()).isEqualTo(3009);
        bank.updateStatus(q.id(),QuestionStatus.ACTIVE);
        jdbc.update("UPDATE knowledge_base_questions SET follow_ups_json='[{\"question\":\" \"},null]' WHERE id=?",q.id());
        var options=api("GET","/api/knowledgebase/"+kb+"/interview-capacity?mainQuestionCount=1",null).path("data").path("followUpOptions");
        assertThat(options.get(0).path("selectable").asBoolean()).isTrue();assertThat(options.get(1).path("availableQuestionCount").asInt()).isZero();
        assertThat(create(kb,"Redis",1,0).path("totalQuestions").asInt()).isEqualTo(1);
    }

    @Test void invalidInputsAndMissingKnowledgeBaseDoNotCreateSessions() throws Exception {
        long kb=document();add(kb,"Redis","A","mid",1,QuestionStatus.ACTIVE);
        for(String query:List.of("mainQuestionCount=0","mainQuestionCount=21","difficulty=expert"))
            assertThat(api("GET","/api/knowledgebase/"+kb+"/interview-capacity?"+query,null).path("code").asInt()).isEqualTo(400);
        for(var body:List.of(request(kb,null,0,0),request(kb,null,1,6),Map.of("knowledgeBaseId",kb,"mainQuestionCount",1,"difficulty","expert")))
            assertThat(api("POST","/api/knowledgebase-interviews/sessions",body).path("code").asInt()).isEqualTo(400);
        assertThat(api("POST","/api/knowledgebase-interviews/sessions",request(99999999L,null,1,0)).path("code").asInt()).isEqualTo(6001);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM interview_sessions WHERE knowledge_base_id=?",Integer.class,kb)).isZero();
        var legacy = api("POST", "/api/knowledgebase-interviews/sessions",
                Map.of("knowledgeBaseId", kb, "mainQuestionCount", 1, "followUpCount", 0, "llmProvider", "not-configured"));
        assertThat(legacy.path("code").asInt()).isEqualTo(200);
        sessionIds.add(legacy.path("data").path("sessionId").asText());
        assertThat(jdbc.queryForObject("SELECT llm_provider FROM interview_sessions WHERE session_id=?", String.class,
                legacy.path("data").path("sessionId").asText())).isNull();
    }

    @Test void questionSnapshotAndSourceSurviveQuestionChangesKnowledgeBaseDeletionAndCacheLoss() throws Exception {
        long kb=document();var original=add(kb,"Redis","原题","mid",1,QuestionStatus.ACTIVE);
        var created=create(kb,"Redis",1,1);String id=created.path("sessionId").asText();
        bank.deleteQuestion(original.id());documents.deleteRecord(kb);redis.delete("interview:questions:"+id);
        var restored=api("GET",path(id,""),null).path("data");
        assertThat(restored.path("knowledgeBaseId").asLong()).isEqualTo(kb);assertThat(restored.path("interviewCategory").asText()).isEqualTo("Redis");
        assertThat(restored.path("questions").get(0).path("question").asText()).isEqualTo("原题");
        var detail=api("GET",path(id,"/details"),null).path("data");assertThat(detail.path("sourceType").asText()).isEqualTo("KNOWLEDGE_BASE");
        assertThat(detail.path("knowledgeBaseId").asLong()).isEqualTo(kb);
        var list=api("GET","/api/interview/sessions",null).path("data");
        boolean found=false;
        for(var item:list) if(id.equals(item.path("sessionId").asText())) {
            found=true;assertThat(item.path("sourceType").asText()).isEqualTo("KNOWLEDGE_BASE");
            assertThat(item.path("knowledgeBaseId").asLong()).isEqualTo(kb);assertThat(item.path("interviewCategory").asText()).isEqualTo("Redis");
        }
        assertThat(found).isTrue();
        assertThat(api("GET",path(id,"/question"),null).path("data").path("question").path("question").asText()).isEqualTo("原题");
    }

    @Test void draftSubmitAsyncEvaluationHistoryAndPdfUseQuestionBankReferences() throws Exception {
        long kb=document();add(kb,"Redis","A","mid",1,QuestionStatus.ACTIVE);var session=create(kb,"Redis",1,1);
        String id=session.path("sessionId").asText();evaluationProperties.setEnabled(true);consumer.start();
        assertThat(api("PUT",path(id,"/answers"),Map.of("questionIndex",0,"answer","我的草稿")).path("code").asInt()).isEqualTo(200);
        redis.delete("interview:questions:"+id);
        assertThat(api("GET",path(id,""),null).path("data").path("questions").get(0).path("userAnswer").asText()).isEqualTo("我的草稿");
        ai.started=new CountDownLatch(1);ai.release=new CountDownLatch(1);
        for(int i=0;i<2;i++) assertThat(api("POST",path(id,"/answers"),Map.of("questionIndex",i,"answer","用户答案")).path("code").asInt()).isEqualTo(200);
        assertThat(ai.started.await(5,TimeUnit.SECONDS)).isTrue();
        assertThat(api("GET",path(id,"/details"),null).path("data").path("evaluateStatus").asText()).isEqualTo("PROCESSING");
        assertThat(ai.evaluationPrompt.get()).contains("题库参考答案A","题库评分规则A","题库要点A");
        ai.release.countDown();awaitReport(id);
        var report=api("GET",path(id,"/report"),null).path("data");
        assertThat(report.path("referenceAnswers").get(0).path("referenceAnswer").asText()).isEqualTo("题库参考答案A");
        assertThat(report.path("referenceAnswers").get(1).path("referenceAnswer").asText()).isEqualTo("题库参考答案A追问0");
        assertThat(api("GET",path(id,"/details"),null).path("data").path("sourceType").asText()).isEqualTo("KNOWLEDGE_BASE");
        var pdf=http.send(HttpRequest.newBuilder(URI.create(url(path(id,"/export")))).GET().build(),HttpResponse.BodyHandlers.ofByteArray());
        assertThat(new String(pdf.body(),0,5,java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        assertThat(ai.questionCalls).hasValue(0);assertThat(ai.evaluationCalls).hasValue(1);
    }

    private long document() {
        var kb=new KnowledgeBaseEntity();kb.setName("知识库面试测试");kb.setOriginalFilename("kb.txt");kb.setFileSize(100L);kb.setContentType("text/plain");
        kb.setFileHash(UUID.randomUUID().toString());kb.setStorageKey("test/"+UUID.randomUUID());kb.setStorageUrl("http://test.invalid/file");
        kb.setDocumentText("题库正文");kb.setTextLength(4);documents.save(kb);documentIds.add(kb.getId());return kb.getId();
    }
    private QuestionDTO add(long kb,String category,String question,String difficulty,int count,QuestionStatus status) {
        var follow=java.util.stream.IntStream.range(0,count).mapToObj(i -> new FollowUp(question+"追问"+i,"题库参考答案"+question+"追问"+i,List.of("追问要点"),"追问规则")).toList();
        return bank.createQuestion(kb,new SaveQuestionRequest(difficulty,null,category,question,null,"题库参考答案"+question,
                List.of("题库要点"+question),"题库评分规则"+question,follow,"来源正文",status));
    }
    private Map<String,Object> request(long kb,String category,int main,int follow) {
        var request=new HashMap<String,Object>();request.put("knowledgeBaseId",kb);request.put("mainQuestionCount",main);request.put("followUpCount",follow);
        if(category!=null) request.put("category",category);return request;
    }
    private JsonNode create(long kb,String category,int main,int follow) throws Exception {
        var response=api("POST","/api/knowledgebase-interviews/sessions",request(kb,category,main,follow));
        assertThat(response.path("code").asInt()).as(response.toString()).isEqualTo(200);
        var data=response.path("data");sessionIds.add(data.path("sessionId").asText());return data;
    }
    private void awaitReport(String id) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(12);
        while(System.nanoTime()<deadline) {
            if("COMPLETED".equals(api("GET",path(id,"/details"),null).path("data").path("evaluateStatus").asText())) return;
            Thread.sleep(50);
        }
        throw new AssertionError("等待题库面试评估超时");
    }
    private String path(String id,String suffix){return "/api/interview/sessions/"+id+suffix;}
    private String url(String path){return "http://127.0.0.1:"+port+path;}
    private JsonNode api(String method,String path,Object body) throws Exception {
        var request=HttpRequest.newBuilder(URI.create(url(path))).header("Content-Type","application/json")
                .method(method,body==null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        return json.readTree(http.send(request,HttpResponse.BodyHandlers.ofString()).body());
    }
}
