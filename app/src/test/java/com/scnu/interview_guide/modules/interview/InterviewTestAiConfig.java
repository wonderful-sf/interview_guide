package com.scnu.interview_guide.modules.interview;

import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.regex.Pattern;
import static com.scnu.interview_guide.testsupport.PythonAiStub.stubGeneration;
import static org.mockito.Mockito.spy;

/** 按 Python 接口合同生成合成结果，验证 Java 的面试流程与持久化。 */
@TestConfiguration(proxyBeanMethods = false)
public class InterviewTestAiConfig {
    public static class State {
        public final AtomicInteger questionCalls = new AtomicInteger();
        public final AtomicReference<String> evaluationPrompt = new AtomicReference<>();
        public final AtomicInteger evaluationCalls = new AtomicInteger();
        public final AtomicBoolean failEvaluation = new AtomicBoolean();
        public volatile CountDownLatch started = new CountDownLatch(0);
        public volatile CountDownLatch release = new CountDownLatch(0);
        public long delayMillis;
    }
    @Bean State testAiState(@org.springframework.beans.factory.annotation.Value("${interview.test.evaluation-delay-ms:0}") long delayMillis) {
        var state = new State(); state.delayMillis = delayMillis; return state;
    }
    @Bean @Primary PythonAiClient testPythonAiClient(State state, @Qualifier("pythonAiClient") PythonAiClient transport) {
        var client = spy(transport);
        stubGeneration(client, operation -> operation.startsWith("interview-"), (operation, input) -> {
            String result;
            if (operation.equals("interview-evaluation")) {
                String content = input.toString();
                state.evaluationPrompt.set(content);
                state.evaluationCalls.incrementAndGet(); state.started.countDown();
                if (state.delayMillis > 0) try { Thread.sleep(state.delayMillis); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                try { if (!state.release.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("test barrier timeout"); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                if (state.failEvaluation.get()) throw new IllegalStateException("private simulated failure");
                var indexes = new LinkedHashSet<Integer>();
                var matcher = Pattern.compile("questionIndex=(\\d+)").matcher(content);
                while (matcher.find()) indexes.add(Integer.parseInt(matcher.group(1)));
                String evaluations = indexes.stream().map(i -> "{\"questionIndex\":" + i
                        + ",\"score\":75,\"feedback\":\"基础正确，可以补充事务边界\",\"referenceAnswer\":\"使用数据库事务保持一致性\",\"keyPoints\":[\"原子性\",\"一致性\"]}")
                        .collect(java.util.stream.Collectors.joining(","));
                result = "{\"overallFeedback\":\"具备基础，建议加强原理\",\"strengths\":[\"概念清晰\"],\"improvements\":[\"补充实例\"],\"questionEvaluations\":[" + evaluations + "]}";
            } else if (operation.equals("interview-questions")) {
                state.questionCalls.incrementAndGet();
                int count = (int) input.get("questionCount");
                var questions = new ArrayList<String>();
                for (int i = 0; i < count; i++) questions.add("{\"question\":\"请解释数据库事务的原子性，第" + i
                        + "题\",\"type\":\"MYSQL\",\"category\":\"MySQL\",\"topicSummary\":\"事务原子性\",\"followUps\":[\"失败时如何回滚？\"]}");
                result = "{\"questions\":[" + String.join(",", questions) + "]}";
            } else if (operation.equals("interview-jd")) {
                result = "{\"categories\":[{\"key\":\"MYSQL\",\"label\":\"MySQL\",\"priority\":\"CORE\",\"ref\":\"mysql.md\",\"shared\":true}]}";
            } else {
                result = "{\"overallFeedback\":\"表现稳定，继续练习\",\"strengths\":[\"基础清晰\"],\"improvements\":[\"深化原理\"]}";
            }
            return result;
        });
        return client;
    }
}
