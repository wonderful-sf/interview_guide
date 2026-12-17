package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.common.ai.EmbeddingAccess;
import com.scnu.interview_guide.infrastructure.ai.AiServiceProperties;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.infrastructure.ai.PythonAiProperties;
import com.scnu.interview_guide.infrastructure.ai.VectorChunk;
import com.scnu.interview_guide.modules.knowledgebase.dto.QueryRequest;
import com.scnu.interview_guide.modules.knowledgebase.dto.RagMessage;
import com.scnu.interview_guide.modules.knowledgebase.mapper.KnowledgeBaseMapper;
import com.scnu.interview_guide.modules.knowledgebase.mapper.KnowledgeBaseVectorMapper;
import com.scnu.interview_guide.modules.knowledgebase.metrics.RagMetrics;
import com.scnu.interview_guide.modules.knowledgebase.service.*;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** CRAG 继续沿用 chunks 协议，历史与父块证据贯穿同步和 SSE 问答。 */
class KnowledgeBaseCragBridgeTests {
    private static final List<Long> SCOPE = List.of(7L);
    private static final List<RagMessage> HISTORY = List.of(new RagMessage("user", "什么是事务传播？"));
    private static final String PARENT = "父块完整语义：事务传播在调用边界沿用或创建事务。" + "尾部证据。".repeat(60);

    @Test void existingAndHistoryBridgeMethodsUseSameEndpointAndContract() throws Exception {
        var json = new ObjectMapper();
        var captured = new AtomicReference<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/v1/ai/knowledge-vector-search", exchange -> {
            try (exchange) {
                captured.set(json.readTree(exchange.getRequestBody().readAllBytes()));
                byte[] body = "{\"chunks\":[]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var properties = new PythonAiProperties();
            properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            var client = new PythonAiClient(properties, new AiServiceProperties());
            assertThat(client.searchKnowledgeVectors("事务", SCOPE, 6, .28)).isEmpty();
            assertThat(captured.get().path("history").size()).isZero();
            assertThat(client.searchKnowledgeVectors("它呢", SCOPE, 6, .28, HISTORY)).isEmpty();
            assertThat(captured.get().path("history").get(0).path("content").asString()).isEqualTo("什么是事务传播？");
            assertThat(captured.get().path("kbIds").get(0).asLong()).isEqualTo(7L);
            assertThat(captured.get().path("minScore").asDouble()).isEqualTo(.28);
        } finally {
            server.stop(0);
        }
    }

    @Test void vectorServicePassesHistoryWithoutExpandingScope() {
        var client = mock(PythonAiClient.class);
        var service = new KnowledgeBaseVectorService(mock(KnowledgeBaseMapper.class), mock(KnowledgeBaseChunkService.class),
                client, mock(KnowledgeBaseVectorMapper.class), mock(KnowledgeBasePersistenceService.class),
                mock(KnowledgeBaseVectorTaskService.class));
        when(client.searchKnowledgeVectors("它呢", SCOPE, 6, .28, HISTORY, true)).thenReturn(List.of(hit()));
        assertThat(service.similaritySearch(" 它呢 ", SCOPE, 6, .28, HISTORY)).containsExactly(hit());
        verify(client).searchKnowledgeVectors("它呢", SCOPE, 6, .28, HISTORY, true);
        verifyNoMoreInteractions(client);
    }

    @Test void synchronousAnswerReceivesFullParentEvidence() {
        var vectors = mock(KnowledgeBaseVectorService.class);
        when(vectors.similaritySearch("事务", SCOPE, 20, .25)).thenReturn(List.of(hit()));
        var client = mock(PythonAiClient.class);
        when(client.generate(eq("knowledge-answer"), anyMap(), eq(PythonAiClient.TextResult.class))).thenAnswer(call -> {
            Map<String, ?> input = call.getArgument(1);
            assertThat(input.get("context").toString()).contains(PARENT, "章节：数据库", "[S1]");
            return new PythonAiClient.TextResult("依据 [S1] 的上下文回答。");
        });
        assertThat(service(vectors, client).queryKnowledgeBase(new QueryRequest(SCOPE, "事务")).answer())
                .contains("参考片段", "[S1]");
        verify(client).generate(eq("knowledge-answer"), anyMap(), eq(PythonAiClient.TextResult.class));
    }

    @Test void streamingAnswerPassesHistoryToRetrievalAndUsesSameParentEvidence() {
        var vectors = mock(KnowledgeBaseVectorService.class);
        when(vectors.similaritySearch("它呢", SCOPE, 20, .25, HISTORY)).thenReturn(List.of(hit()));
        var client = mock(PythonAiClient.class);
        when(client.streamKnowledgeAnswer(anyMap())).thenAnswer(call -> {
            Map<String, ?> input = call.getArgument(0);
            assertThat(input.get("context").toString()).contains(PARENT, "[S1]");
            assertThat(input.get("history")).isEqualTo(HISTORY);
            return Flux.just("依据 [S1] 回答。");
        });
        String answer = String.join("", service(vectors, client)
                .answerQuestionStream(new QueryRequest(SCOPE, "它呢"), HISTORY)
                .collectList().block(Duration.ofSeconds(5)));
        assertThat(answer).contains("参考片段", "依据 [S1]");
        verify(vectors).similaritySearch("它呢", SCOPE, 20, .25, HISTORY);
    }

    private VectorChunk hit() {
        return new VectorChunk("verified", "短索引片段", Map.of("kb_id", "7", "parent_content", PARENT,
                "section_path", "数据库 > 事务传播"), .03);
    }

    private KnowledgeBaseQueryService service(KnowledgeBaseVectorService vectors, PythonAiClient client) {
        var beans = new StaticListableBeanFactory();
        beans.addBean("vectors", vectors);
        var lists = mock(KnowledgeBaseListService.class);
        when(lists.getKnowledgeBaseNames(SCOPE)).thenReturn(List.of("事务笔记"));
        var properties = new KnowledgeBaseQueryProperties();
        properties.getRewrite().setEnabled(false);
        return new KnowledgeBaseQueryService(beans.getBeanProvider(KnowledgeBaseVectorService.class), lists,
                mock(KnowledgeBasePersistenceService.class), client, properties,
                new RagMetrics(beans.getBeanProvider(MeterRegistry.class), properties), new EmbeddingAccess());
    }
}
