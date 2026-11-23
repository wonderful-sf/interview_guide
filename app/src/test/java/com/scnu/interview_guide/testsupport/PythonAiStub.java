package com.scnu.interview_guide.testsupport;

import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Predicate;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public final class PythonAiStub {
    private PythonAiStub() {}

    /** 模拟 Python 内部接口，并使用实际 DTO 反序列化响应。 */
    public static PythonAiClient responses(BiFunction<String, Map<String, ?>, String> response) {
        var client = mock(PythonAiClient.class);
        stubGeneration(client, operation -> true, response);
        return client;
    }

    /** Spring 集成场景可只替换面试调用，保留其他 Python HTTP 请求。 */
    public static void stubGeneration(PythonAiClient client, Predicate<String> handles,
                                      BiFunction<String, Map<String, ?>, String> response) {
        var mapper = JsonMapper.builder().build();
        doAnswer(call -> {
            String json = response.apply(call.getArgument(0), call.getArgument(1));
            return json == null ? null : mapper.readValue(json, (Class<?>) call.getArgument(2));
        }).when(client).generate(argThat(operation -> operation != null && handles.test(operation)), anyMap(), any());
    }
}
